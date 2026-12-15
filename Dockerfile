FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B dependency:go-offline
COPY src ./src
RUN mvn -B package -DskipTests

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
COPY --from=build /app/target/barq.jar app.jar
COPY db/migrations /flyway-sql/migrations
USER nobody
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
