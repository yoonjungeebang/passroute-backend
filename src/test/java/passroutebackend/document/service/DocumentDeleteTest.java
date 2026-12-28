package passroutebackend.document.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import passroutebackend.document.entity.Document;
import passroutebackend.document.entity.Document.DocumentType;
import passroutebackend.document.entity.Document.EmbedStatus;
import passroutebackend.document.entity.DocumentAnalysis;
import passroutebackend.document.repository.DocumentAnalysisRepository;
import passroutebackend.document.repository.DocumentRepository;
import passroutebackend.global.client.AiServerClient;
import passroutebackend.global.config.S3TestConfig;
import passroutebackend.global.exception.CustomException;
import passroutebackend.user.entity.AuthProvider;
import passroutebackend.user.entity.User;
import passroutebackend.user.repository.UserRepository;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

// 트랜잭션 경계를 확인하므로 테스트에 @Transactional을 붙이지 않고 직접 정리한다
@SpringBootTest
@ActiveProfiles("test")
@Import({S3TestConfig.class, DocumentDeleteTest.AiServerConfig.class})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("문서 삭제")
class DocumentDeleteTest {

  @Autowired private DocumentService service;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private DocumentAnalysisRepository analysisRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private MockRestServiceServer aiServer;
  @Autowired private S3Client s3Client;
  @MockBean private RedisTemplate<String, String> redisTemplate;

  private User user;
  private Document document;

  @BeforeEach
  void setUp() {
    aiServer.reset();
    reset(s3Client);
    user = userRepository.save(User.builder()
        .email("delete@test.com").name("테스트").provider(AuthProvider.LOCAL).build());
    document = documentRepository.save(Document.builder()
        .user(user).type(DocumentType.RESUME)
        .s3Url("https://test.s3.ap-northeast-2.amazonaws.com/users/1/resume/a.pdf")
        .originalFilename("a.pdf").version(1).isActive(true).isRepresentative(false)
        .embedStatus(EmbedStatus.DONE).uploadedAt(LocalDateTime.now()).build());
    analysisRepository.save(new DocumentAnalysis(document, "이력서 전체 글", LocalDateTime.now()));
  }

  @AfterEach
  void tearDown() {
    analysisRepository.findByDocument(document).ifPresent(analysisRepository::delete);
    documentRepository.delete(document);
    userRepository.delete(user);
  }

  @Test
  @DisplayName("조각, PDF, 전체 글을 모두 지운다")
  void deletesEverything() {
    aiServerResponds(twice(), withSuccess());

    service.deleteDocument(user.getId(), document.getId());

    aiServer.verify();
    verify(s3Client).deleteObject(any(DeleteObjectRequest.class));
    assertThat(analysisRepository.findByDocument(document)).isEmpty();
    assertThat(isDeleted()).isTrue();
  }

  @Test
  @DisplayName("전체 글이 없는 문서도 지운다")
  void deletesDocumentWithoutText() {
    analysisRepository.findByDocument(document).ifPresent(analysisRepository::delete);
    aiServerResponds(twice(), withSuccess());

    service.deleteDocument(user.getId(), document.getId());

    aiServer.verify();
    assertThat(isDeleted()).isTrue();
  }

  @Test
  @DisplayName("조각을 지우지 못하면 아무것도 지우지 않고 실패를 알린다")
  void keepsDocumentWhenAiServerFails(CapturedOutput output) {
    aiServerResponds(once(), withServerError());

    assertThatThrownBy(() -> service.deleteDocument(user.getId(), document.getId()))
        .isInstanceOfSatisfying(CustomException.class, e ->
            assertThat(e.getErrorCode().getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

    verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));
    assertThat(analysisRepository.findByDocument(document)).isPresent();
    assertThat(isDeleted()).isFalse();
    assertThat(output).containsPattern("ERROR.*문서를 삭제하지 않음.*documentId=" + document.getId());
    assertThat(errorLines(output)).isEqualTo(1);
  }

  @Test
  @DisplayName("실패한 뒤 다시 시도하면 지워진다")
  void succeedsOnRetry() {
    aiServerResponds(once(), withServerError());
    assertThatThrownBy(() -> service.deleteDocument(user.getId(), document.getId()));
    aiServer.reset();
    aiServerResponds(twice(), withSuccess());

    service.deleteDocument(user.getId(), document.getId());

    assertThat(isDeleted()).isTrue();
  }

  @Test
  @DisplayName("PDF를 지우지 못하면 문서가 남아 다시 지울 수 있다")
  void canRetryWhenS3Fails() {
    when(s3Client.deleteObject(any(DeleteObjectRequest.class)))
        .thenThrow(SdkClientException.create("S3 연결 실패"))
        .thenReturn(DeleteObjectResponse.builder().build());
    aiServerResponds(once(), withSuccess());
    assertThatThrownBy(() -> service.deleteDocument(user.getId(), document.getId()));
    aiServer.verify();
    assertThat(isDeleted()).isFalse();
    aiServer.reset();
    aiServerResponds(twice(), withSuccess());

    service.deleteDocument(user.getId(), document.getId());

    assertThat(isDeleted()).isTrue();
  }

  @Test
  @DisplayName("삭제 표시 뒤 조각을 다시 지우지 못하면 삭제는 유지하고 오류를 남긴다")
  void staysDeletedWhenSecondChunkDeleteFails(CapturedOutput output) {
    aiServerResponds(once(), withSuccess());
    aiServerResponds(once(), withServerError());

    assertThatCode(() -> service.deleteDocument(user.getId(), document.getId()))
        .doesNotThrowAnyException();

    aiServer.verify();
    assertThat(isDeleted()).isTrue();
    assertThat(output).containsPattern("ERROR.*문서 삭제는 완료.*조각이 남았을 수 있음.*documentId="
        + document.getId());
    assertThat(errorLines(output)).isEqualTo(1);
  }

  @Test
  @DisplayName("이미 삭제한 문서를 다시 지워도 오류가 나지 않는다")
  void deletesTwice() {
    aiServerResponds(twice(), withSuccess());
    service.deleteDocument(user.getId(), document.getId());
    aiServer.verify();
    aiServer.reset();
    aiServerResponds(twice(), withSuccess());

    assertThatCode(() -> service.deleteDocument(user.getId(), document.getId()))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("AI 서버를 부르는 동안 DB 트랜잭션을 잡지 않는다")
  void callsAiServerOutsideTransaction() {
    AtomicBoolean inTransaction = new AtomicBoolean(false);
    aiServerResponds(twice(), request -> {
      inTransaction.compareAndSet(false,
          TransactionSynchronizationManager.isActualTransactionActive());
      return withSuccess().createResponse(request);
    });

    service.deleteDocument(user.getId(), document.getId());

    aiServer.verify();
    assertThat(inTransaction).isFalse();
  }

  private void aiServerResponds(ExpectedCount count, ResponseCreator response) {
    aiServer.expect(count, requestTo("http://ai/resume/documents/" + document.getId()
            + "?user_id=" + user.getId()))
        .andExpect(method(HttpMethod.DELETE))
        .andRespond(response);
  }

  private long errorLines(CapturedOutput output) {
    return output.getAll().lines()
        .filter(line -> line.contains(" ERROR ") && line.contains("documentId=" + document.getId()))
        .count();
  }

  private boolean isDeleted() {
    return documentRepository.findById(document.getId()).orElseThrow().getDeletedAt() != null;
  }

  @TestConfiguration
  static class AiServerConfig {
    private final RestClient.Builder builder = RestClient.builder().baseUrl("http://ai");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    @Bean
    MockRestServiceServer aiServer() {
      return server;
    }

    @Bean
    @Primary
    AiServerClient testAiServerClient() {
      RestClient restClient = builder.build();
      return new AiServerClient(restClient, restClient);
    }
  }
}
