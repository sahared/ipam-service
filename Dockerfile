# Multi-stage build for the Spring Boot IPAM service (ECS / local compose).
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY service/pom.xml service/pom.xml
COPY cli/pom.xml cli/pom.xml
COPY service/src ./service/src
# cli sources are optional for the service image; empty tree keeps the reactor happy
RUN mkdir -p cli/src/main/java
RUN mvn -q -pl service -am -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN groupadd --system ipam && useradd --system --gid ipam --home-dir /app --shell /usr/sbin/nologin ipam
COPY --from=build /workspace/service/target/ipam-service-*.jar /app/app.jar
RUN chown ipam:ipam /app/app.jar
USER ipam
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
