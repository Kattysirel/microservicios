FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:resolve
COPY src ./src
RUN mvn -q -B package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/target/auth-api.jar .
ENV DB_PATH=/app/data/auth.db
RUN mkdir -p /app/data
EXPOSE 8001
CMD ["java", "-jar", "auth-api.jar"]
