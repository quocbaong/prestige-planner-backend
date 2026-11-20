FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /workspace
COPY pom.xml ./pom.xml
COPY payment-service/pom.xml payment-service/pom.xml
# Dependencies get their own layer, rebuilt only when a pom changes, so most builds reuse it
# from the cache instead of downloading every library again.
RUN mvn -B -q -f payment-service/pom.xml dependency:go-offline
COPY payment-service/src payment-service/src
RUN mvn -f payment-service/pom.xml package -DskipTests
FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache wget
WORKDIR /app
RUN addgroup -S spring && adduser -S spring -G spring
USER spring:spring
COPY --from=build /workspace/payment-service/target/payment-service-1.0.0-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java","-jar","app.jar"]
