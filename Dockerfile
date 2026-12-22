# Beş servisin ortak dosyası. Derleme katmanı aynıdır, bir kez çalışır; SERVICE yalnızca
# hangi jar'ın alınacağını seçer.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -Dmaven.test.skip=true -pl '!e2e-tests' package

FROM eclipse-temurin:25-jre-alpine
ARG SERVICE
RUN adduser -D -H app
USER app
COPY --from=build /src/${SERVICE}/target/${SERVICE}-*.jar /app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
