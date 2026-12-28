package passroutebackend.document.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import passroutebackend.document.entity.Document;
import passroutebackend.document.entity.Document.DocumentType;
import passroutebackend.document.entity.Document.EmbedStatus;
import passroutebackend.document.repository.DocumentAnalysisRepository;
import passroutebackend.document.repository.DocumentRepository;
import passroutebackend.global.client.AiServerClient;
import passroutebackend.user.entity.User;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class DocumentExtractionServiceTest {

  private static final Long USER_ID = 1L;
  private static final Long DOCUMENT_ID = 15L;

  @Test
  @DisplayName("추출한 글을 문서 ID와 함께 AI 서버에 저장한다")
  void storesTextWithDocumentId() throws Exception {
    User user = mock(User.class);
    when(user.getId()).thenReturn(USER_ID);
    Document document = Document.builder()
        .id(DOCUMENT_ID)
        .user(user)
        .type(DocumentType.PORTFOLIO)
        .embedStatus(EmbedStatus.PENDING)
        .build();
    DocumentRepository documentRepository = mock(DocumentRepository.class);
    when(documentRepository.findById(DOCUMENT_ID)).thenReturn(Optional.of(document));
    when(documentRepository.findByIdForUpdate(DOCUMENT_ID))
        .thenReturn(Optional.of(document));
    S3Client s3Client = mock(S3Client.class);
    when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(pdf("Kafka portfolio"));

    RestClient.Builder builder = RestClient.builder().baseUrl("http://ai");
    MockRestServiceServer aiServer = MockRestServiceServer.bindTo(builder).build();
    aiServer.expect(requestTo("http://ai/resume/documents/store"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(jsonPath("$.user_id").value("1"))
        .andExpect(jsonPath("$.document_id").value(15))
        .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.containsString("Kafka portfolio")))
        .andExpect(jsonPath("$.doc_type").value("portfolio"))
        .andRespond(withSuccess());
    RestClient restClient = builder.build();

    DocumentExtractionService service = new DocumentExtractionService(
        s3Client,
        new DocumentTransactionService(documentRepository, mock(DocumentAnalysisRepository.class)),
        new AiServerClient(restClient, restClient));
    ReflectionTestUtils.setField(service, "bucket", "test");

    service.extractAsync(DOCUMENT_ID, "users/1/portfolio/a.pdf");

    aiServer.verify();
    assertThat(document.getEmbedStatus()).isEqualTo(EmbedStatus.DONE);
  }

  private ResponseInputStream<GetObjectResponse> pdf(String text) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (PDDocument pdf = new PDDocument()) {
      PDPage page = new PDPage();
      pdf.addPage(page);
      try (PDPageContentStream content = new PDPageContentStream(pdf, page)) {
        content.beginText();
        content.setFont(PDType1Font.HELVETICA, 12);
        content.newLineAtOffset(50, 700);
        content.showText(text);
        content.endText();
      }
      pdf.save(out);
    }
    return new ResponseInputStream<>(GetObjectResponse.builder().build(),
        AbortableInputStream.create(new ByteArrayInputStream(out.toByteArray())));
  }
}
