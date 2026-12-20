package com.seatsync;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.CookieManager;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Two independent Java processes, separate HTTP sessions, and one disposable database. */
@Testcontainers
class ProcessRestartTest {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:16.6");
    private static final String EVENT="10000000-0000-0000-0000-000000000001";
    private final ObjectMapper json=new ObjectMapper();
    private final List<Path> logs=new java.util.ArrayList<>();
    private record Reply(int status,JsonNode body) {}
    private record Session(HttpClient client,int port,String token,String header) {}

    @Test void twoProcessesKeepExclusiveClaimsAfterRestartAndConcurrentCleanup() throws Exception {
        int a,b; try(ServerSocket one=new ServerSocket(0);ServerSocket two=new ServerSocket(0)){a=one.getLocalPort();b=two.getLocalPort();}
        Process first=null,second=null,restarted=null; ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            first=start(a); second=start(b);
            Session buyer1=login(a,"buyer1@seatsync.local"), buyer2=login(b,"buyer2@seatsync.local");
            CyclicBarrier gate=new CyclicBarrier(2);
            Future<Reply> race1=pool.submit(()->{gate.await(15,TimeUnit.SECONDS);return hold(buyer1);});
            Future<Reply> race2=pool.submit(()->{gate.await(15,TimeUnit.SECONDS);return hold(buyer2);});
            Reply one=race1.get(40,TimeUnit.SECONDS), two=race2.get(40,TimeUnit.SECONDS);
            assertThat(List.of(one.status,two.status)).containsExactlyInAnyOrder(201,409);
            Reply winner=one.status==201?one:two; Reply loser=one.status==409?one:two;
            assertThat(loser.body.path("code").asText()).isEqualTo("SEAT_UNAVAILABLE");
            String oldId=winner.body.path("reservationId").asText();
            int winnerPort=one.status==201?a:b; String winnerEmail=one.status==201?"buyer1@seatsync.local":"buyer2@seatsync.local";
            Session loserSession=one.status==201?buyer2:buyer1;
            if(winnerPort==a){stop(first);first=null;} else {stop(second);second=null;}
            restarted=start(winnerPort);
            Session winnerAgain=login(winnerPort,winnerEmail);
            assertThat(seatState(winnerAgain.client,winnerPort,"A7")).isEqualTo("HELD");
            try(var connection=DriverManager.getConnection(DB.getJdbcUrl(),DB.getUsername(),DB.getPassword());
                var update=connection.prepareStatement("UPDATE reservations SET expires_at=clock_timestamp()-interval '1 second' WHERE id=?")) {
                update.setObject(1,UUID.fromString(oldId));assertThat(update.executeUpdate()).isEqualTo(1);
            }
            Reply newHold=hold(loserSession); assertThat(newHold.status).isEqualTo(201); String newId=newHold.body.path("reservationId").asText();
            awaitExpiry(oldId);
            assertThat(post(winnerAgain,"/api/reservations/"+oldId+"/confirm",null).status).isEqualTo(410);
            assertThat(currentPointer()).isEqualTo(UUID.fromString(newId));
            assertThat(seatState(winnerAgain.client,winnerPort,"A7")).isEqualTo("HELD");
            try(var c=DriverManager.getConnection(DB.getJdbcUrl(),DB.getUsername(),DB.getPassword());var statement=c.createStatement();
                var resource=getClass().getResourceAsStream("/audit/reservation_audit.sql")) {
                String sql=new String(java.util.Objects.requireNonNull(resource).readAllBytes(),StandardCharsets.UTF_8);
                try(var result=statement.executeQuery(sql)){assertThat(result.next()).as("independent database audit").isFalse();}
            }
        } finally {pool.shutdownNow();stop(restarted);stop(first);stop(second);}
    }
    private Process start(int port) throws Exception {
        Path log=Path.of("target","process-restart-"+port+"-"+UUID.randomUUID()+".log").toAbsolutePath(); Files.createDirectories(log.getParent()); logs.add(log);
        String java=Path.of(System.getProperty("java.home"),"bin",System.getProperty("os.name").toLowerCase().contains("win")?"java.exe":"java").toString();
        String classpath=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));
        Process process=new ProcessBuilder(java,"-Xmx256m","-cp",classpath,"com.seatsync.SeatSyncApplication",
            "--server.port="+port,"--server.address=127.0.0.1","--spring.profiles.active=local",
            "--spring.datasource.url="+DB.getJdbcUrl(),"--spring.datasource.username="+DB.getUsername(),"--spring.datasource.password="+DB.getPassword(),
            "--seatsync.hold-duration=PT2M","--seatsync.expiry.interval-ms=1000")
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(75);
        while(System.nanoTime()<deadline) {
            if(!process.isAlive()) throw new AssertionError("API process exited; see "+log);
            try {var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/auth/csrf")).timeout(Duration.ofSeconds(2)).GET().build(),HttpResponse.BodyHandlers.discarding()); if(response.statusCode()==200)return process;} catch(java.io.IOException ignored) {}
            Thread.sleep(200);
        }
        stop(process);throw new AssertionError("API process did not become ready; see "+log);
    }
    private void stop(Process process) throws InterruptedException {
        if(process==null)return; process.destroy(); if(!process.waitFor(8,TimeUnit.SECONDS)){process.destroyForcibly();process.waitFor(8,TimeUnit.SECONDS);}
    }
    private Session login(int port,String email) throws Exception {
        HttpClient client=HttpClient.newBuilder().cookieHandler(new CookieManager()).connectTimeout(Duration.ofSeconds(3)).build();
        JsonNode initial=get(client,port,"/api/auth/csrf").body;
        Session provisional=new Session(client,port,initial.path("token").asText(),initial.path("headerName").asText());
        Reply login=postWithoutKey(provisional,"/api/auth/login",json.writeValueAsString(java.util.Map.of("email",email,"password","seatsync-local-demo")));
        assertThat(login.status).isEqualTo(200); JsonNode fresh=get(client,port,"/api/auth/csrf").body;
        return new Session(client,port,fresh.path("token").asText(),fresh.path("headerName").asText());
    }
    private Reply hold(Session user) throws Exception {return post(user,"/api/events/"+EVENT+"/holds","{\"seatIds\":[\"A7\"]}");}
    private Reply post(Session s,String path,String body) throws Exception { return post(s,path,body,true); }
    private Reply postWithoutKey(Session s,String path,String body) throws Exception { return post(s,path,body,false); }
    private Reply post(Session s,String path,String body,boolean keyed) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+s.port+path)).timeout(Duration.ofSeconds(20)).header(s.header,s.token).header("Content-Type","application/json");
        if(keyed)builder.header("Idempotency-Key",UUID.randomUUID().toString());
        var response=s.client.send(builder.POST(body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(),json.readTree(response.body()));
    }
    private Reply get(HttpClient client,int port,String path) throws Exception {
        var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(10)).GET().build(),HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(),json.readTree(response.body()));
    }
    private String seatState(HttpClient client,int port,String seat) throws Exception {
        Reply response=get(client,port,"/api/events/"+EVENT+"/seats");assertThat(response.status).isEqualTo(200);
        for(JsonNode item:response.body.path("seats")) if(item.path("id").asText().equals(seat))return item.path("state").asText();
        throw new AssertionError("Seat not found: "+seat);
    }
    private void awaitExpiry(String id) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while(System.nanoTime()<deadline){try(var c=DriverManager.getConnection(DB.getJdbcUrl(),DB.getUsername(),DB.getPassword());var q=c.prepareStatement("SELECT state FROM reservations WHERE id=?")){q.setObject(1,UUID.fromString(id));try(var rs=q.executeQuery()){if(rs.next() && rs.getString(1).equals("EXPIRED"))return;}}Thread.sleep(100);}
        throw new AssertionError("Neither cleaner expired the old hold");
    }
    private UUID currentPointer() throws Exception {
        try(var c=DriverManager.getConnection(DB.getJdbcUrl(),DB.getUsername(),DB.getPassword());var q=c.prepareStatement("SELECT current_reservation_id FROM event_seats WHERE event_id=? AND seat_id='A7'")){q.setObject(1,UUID.fromString(EVENT));try(var rs=q.executeQuery()){if(!rs.next())throw new AssertionError("Missing seat");return rs.getObject(1,UUID.class);}}
    }
}
