FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY api/pom.xml ./pom.xml
RUN mvn -B -ntp dependency:go-offline
COPY api/src ./src
RUN mvn -B -ntp package -DskipTests

FROM eclipse-temurin:21.0.13_9-jre
WORKDIR /app
COPY --from=build /build/target/seatsync-api-0.1.0-SNAPSHOT.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
