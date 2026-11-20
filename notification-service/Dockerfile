FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /workspace
COPY pom.xml ./pom.xml
COPY notification-service/pom.xml notification-service/pom.xml
# Dependencies get their own layer, rebuilt only when a pom changes, so most builds reuse it
# from the cache instead of downloading every library again.
RUN mvn -B -q -f notification-service/pom.xml dependency:go-offline
COPY notification-service/src notification-service/src
RUN mvn -f notification-service/pom.xml package -DskipTests
FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache wget
WORKDIR /app
RUN addgroup -S spring && adduser -S spring -G spring
USER spring:spring
COPY --from=build /workspace/notification-service/target/notification-service-1.0.0-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java","-jar","app.jar"]
