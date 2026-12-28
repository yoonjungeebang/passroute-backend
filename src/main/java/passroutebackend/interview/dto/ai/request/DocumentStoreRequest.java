package passroutebackend.interview.dto.ai.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class DocumentStoreRequest {

  @JsonProperty("user_id")
  private final String userId;

  @JsonProperty("document_id")
  private final Long documentId;

  @JsonProperty("text")
  private final String text;

  @JsonProperty("doc_type")
  private final String docType;
}
