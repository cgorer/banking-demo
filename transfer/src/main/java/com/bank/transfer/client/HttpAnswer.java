package com.bank.transfer.client;

import org.springframework.http.MediaType;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/** Sonuna kadar okunmuş bir HTTP cevabı. */
record HttpAnswer(int status, MediaType contentType, byte[] body) {

  boolean isSuccessful() {
    return status >= 200 && status < 300;
  }

  /** JSON gövdedeki metin alanı; gövde JSON değilse ya da alan yoksa boş metin. */
  String text(String field) {
    return json().path(field).asString("");
  }

  /** Sözleşmedeki hata kodu; {@code application/problem+json} değilse boş metin. */
  String problemCode() {
    return MediaType.APPLICATION_PROBLEM_JSON.isCompatibleWith(contentType) ? text("code") : "";
  }

  private JsonNode json() {
    try {
      return JsonMapper.shared().readTree(body);
    } catch (JacksonException e) {
      return MissingNode.getInstance();
    }
  }
}
