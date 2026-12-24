# Yalnızca dosya taşır, çalıştırılmaz: Strimzi bunu Kafka Connect pod'una salt okunur bağlar.
FROM --platform=$BUILDPLATFORM alpine:3.23 AS plugin
ARG VERSION=3.8.0.Final
ADD --checksum=sha256:2c06bbc7e25dda9c7abcd260fff326896a8b6f54b7e7a77beb1867cd27649346 \
    https://repo1.maven.org/maven2/io/debezium/debezium-connector-postgres/${VERSION}/debezium-connector-postgres-${VERSION}-plugin.tar.gz /plugin.tar.gz
RUN mkdir /plugin && tar -xzf /plugin.tar.gz -C /plugin

FROM scratch
COPY --from=plugin /plugin /
