package com.seatsync;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.*;

@org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(type=org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
@RestController
@RequestMapping("/api")
class AuthController {
    record Credentials(String email,String password) {}
    record Identity(UUID id,String email,String role) {}
    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final HttpSessionSecurityContextRepository contexts;
    private final HttpSessionCsrfTokenRepository csrf;
    AuthController(JdbcTemplate db,PasswordEncoder passwords,HttpSessionSecurityContextRepository contexts,HttpSessionCsrfTokenRepository csrf) {
        this.db=db; this.passwords=passwords; this.contexts=contexts; this.csrf=csrf;
    }
    @GetMapping("/auth/csrf") Map<String,String> token(CsrfToken token) { return Map.of("token",token.getToken(),"headerName",token.getHeaderName()); }
    @PostMapping("/auth/register") ResponseEntity<?> register(@RequestBody Credentials credentials) {
        String email=normalize(credentials.email());
        if (email==null || credentials.password()==null || credentials.password().length()<8 || credentials.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72) throw new ApiException(400,"INVALID_CREDENTIALS","Enter a valid email and a password of 8 to 72 characters.");
        UUID id=UUID.randomUUID();
        try { db.update("INSERT INTO users(id,email,password_hash,role) VALUES (?,?,?,'BUYER')",id,email,passwords.encode(credentials.password())); }
        catch (DuplicateKeyException e) { throw new ApiException(409,"EMAIL_IN_USE","Email is already registered."); }
        return ResponseEntity.status(201).body(new Identity(id,email,"BUYER"));
    }
    @PostMapping("/auth/login") Identity login(@RequestBody Credentials credentials,HttpServletRequest request,HttpServletResponse response) {
        String email=normalize(credentials.email());
        List<Map<String,Object>> rows = email==null ? List.of() : db.queryForList("SELECT id,email,password_hash,role FROM users WHERE email=?",email);
        if (rows.isEmpty() || credentials.password()==null || !passwords.matches(credentials.password(),(String)rows.get(0).get("password_hash"))) throw new ApiException(401,"INVALID_LOGIN","Email or password is incorrect.");
        Map<String,Object> row=rows.get(0); UUID id=(UUID)row.get("id"); String role=(String)row.get("role");
        HttpSession existing=request.getSession(false); if (existing!=null) request.changeSessionId();
        var authentication=new UsernamePasswordAuthenticationToken(id,null,List.of(new SimpleGrantedAuthority("ROLE_"+role)));
        var context=SecurityContextHolder.createEmptyContext(); context.setAuthentication(authentication); SecurityContextHolder.setContext(context);
        contexts.saveContext(context,request,response); csrf.saveToken(null,request,response);
        return new Identity(id,(String)row.get("email"),role);
    }
    @PostMapping("/auth/logout") ResponseEntity<Void> logout(HttpServletRequest request,HttpServletResponse response) {
        csrf.saveToken(null,request,response); HttpSession session=request.getSession(false); if(session!=null) session.invalidate();
        SecurityContextHolder.clearContext(); return ResponseEntity.noContent().build();
    }
    @GetMapping("/me") Identity me(org.springframework.security.core.Authentication auth) {
        UUID id=(UUID)auth.getPrincipal();
        return db.queryForObject("SELECT id,email,role FROM users WHERE id=?",(rs,n)->new Identity(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3)),id);
    }
    private String normalize(String email) {
        if(email==null) return null; String value=email.trim().toLowerCase(Locale.ROOT);
        return value.length()<=254 && value.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+") ? value : null;
    }
}
