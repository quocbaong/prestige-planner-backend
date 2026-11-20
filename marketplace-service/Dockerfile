FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /workspace
COPY pom.xml ./pom.xml
COPY marketplace-service/pom.xml marketplace-service/pom.xml
# Dependencies get their own layer, rebuilt only when a pom changes, so most builds reuse it
# from the cache instead of downloading every library again.
RUN mvn -B -q -f marketplace-service/pom.xml dependency:go-offline
COPY marketplace-service/src marketplace-service/src
RUN mvn -f marketplace-service/pom.xml package -DskipTests -Dmaven.test.skip=true
FROM eclipse-temurin:21-jre-alpine
RUN apk add --no-cache wget
WORKDIR /app
RUN addgroup -S spring && adduser -S spring -G spring
USER spring:spring
COPY --from=build /workspace/marketplace-service/target/marketplace-service-1.0.0-SNAPSHOT.jar app.jar
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=5s --retries=15 --start-period=30s CMD wget -qO- http://127.0.0.1:8080/actuator/health/readiness | grep -q 'UP'
ENTRYPOINT ["java","-jar","app.jar"]
