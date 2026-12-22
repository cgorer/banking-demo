package com.bank.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Path;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** İstek ve cevapları {@code contracts/} altındaki OpenAPI 3.1 dosyasıyla karşılaştırır. */
public final class OpenApiContract {

  private static final String ID = "https://bank.test/contract";

  private final JsonNode document;
  private final SchemaRegistry schemas;

  private OpenApiContract(JsonNode document) {
    this.document = document;
    this.schemas =
        SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            builder -> builder.schemas(Map.of(ID, document.toString())));
  }

  public static OpenApiContract load(String service) {
    var file = Path.of("..", "contracts", service + ".yaml");
    return new OpenApiContract(new YAMLMapper().readTree(file.toFile()));
  }

  public void assertResponse(
      String method, String path, int status, String mediaType, String body) {
    var call = "%s %s -> %d".formatted(method, path, status);
    var responses =
        "/paths/%s/%s/responses/%d".formatted(escape(path), method.toLowerCase(), status);
    var response = document.at(responses);
    assertThat(response.isMissingNode()).as(call + " sözleşmede tanımlı olmalı").isFalse();

    var pointer = response.has("$ref") ? response.get("$ref").asString().substring(1) : responses;
    pointer += "/content/%s/schema".formatted(escape(mediaType));
    assertThat(document.at(pointer).isMissingNode())
        .as(call + " " + mediaType + " sözleşmede tanımlı olmalı")
        .isFalse();

    assertMatches(pointer, body, call);
  }

  public void assertRequest(String method, String path, String body) {
    var call = "%s %s isteği".formatted(method, path);
    var pointer =
        "/paths/%s/%s/requestBody/content/application~1json/schema"
            .formatted(escape(path), method.toLowerCase());
    assertThat(document.at(pointer).isMissingNode())
        .as(call + " sözleşmede tanımlı olmalı")
        .isFalse();
    assertMatches(pointer, body, call);
  }

  private void assertMatches(String pointer, String body, String call) {
    var schema = schemas.getSchema(SchemaLocation.of(ID + "#" + pointer));
    assertThat(schema.validate(body, InputFormat.JSON)).as(call + " " + body).isEmpty();
  }

  private static String escape(String token) {
    return token.replace("~", "~0").replace("/", "~1");
  }
}
