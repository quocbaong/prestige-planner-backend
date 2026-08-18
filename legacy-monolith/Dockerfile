FROM maven:3.9-eclipse-temurin-21-alpine AS builder
WORKDIR /workspace
COPY pom.xml ./pom.xml
COPY legacy-monolith/pom.xml legacy-monolith/pom.xml
COPY legacy-monolith/src legacy-monolith/src
RUN mvn -f legacy-monolith/pom.xml package -DskipTests

FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache wget
WORKDIR /app

# Non-root user
RUN addgroup -S spring && adduser -S spring -G spring
USER spring:spring

COPY --from=builder /workspace/legacy-monolith/target/*.jar app.jar

EXPOSE 8099

ENTRYPOINT ["java", \
    "-Djava.security.egd=file:/dev/./urandom", \
    "-jar", "app.jar"]
