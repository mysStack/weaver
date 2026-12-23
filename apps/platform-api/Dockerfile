# Build the Spring Boot JAR with ./mvnw -f apps/platform-api/pom.xml package first.
ARG JAVA_BASE=eclipse-temurin:21-jre-alpine
FROM ${JAVA_BASE}
WORKDIR /app
COPY target/platform-api-*.jar /app/weaver.jar
USER 65532:65532
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/weaver.jar"]
