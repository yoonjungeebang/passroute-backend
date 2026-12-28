package passroutebackend.document.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import passroutebackend.document.entity.Document;
import passroutebackend.document.entity.Document.DocumentType;
import passroutebackend.document.entity.Document.EmbedStatus;
import passroutebackend.document.entity.DocumentAnalysis;
import passroutebackend.document.repository.DocumentAnalysisRepository;
import passroutebackend.document.repository.DocumentRepository;
import passroutebackend.global.client.AiServerClient;
import passroutebackend.global.config.S3TestConfig;
import passroutebackend.global.exception.CustomException;
import passroutebackend.global.exception.ErrorCode;
import passroutebackend.user.entity.AuthProvider;
import passroutebackend.user.entity.User;
import passroutebackend.user.repository.UserRepository;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

// 추출과 삭제가 서로 다른 스레드에서 커밋하므로 @Transactional을 붙이지 않고 직접 정리한다
@SpringBootTest
@ActiveProfiles("test")
@Import({S3TestConfig.class, DocumentExtractionDeleteTest.AiServerConfig.class})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("글 추출과 문서 삭제")
class DocumentExtractionDeleteTest {

  private static final String S3_KEY = "users/1/resume/a.pdf";

  @Autowired private DocumentExtractionService extractionService;
  @Autowired private DocumentService documentService;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private DocumentAnalysisRepository analysisRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private FakeAiServer aiServer;
  @Autowired private S3Client s3Client;
  @Autowired @Qualifier("documentExtractorExecutor") private Executor executor;
  @MockBean private RedisTemplate<String, String> redisTemplate;

  private User user;
  private Document document;

  @BeforeEach
  void setUp() throws Exception {
    aiServer.clear();
    reset(s3Client);
    byte[] pdf = pdf("Kafka resume");
    when(s3Client.getObject(any(GetObjectRequest.class))).thenAnswer(call -> stream(pdf));
    user = userRepository.save(User.builder()
        .email("extract@test.com").name("테스트").provider(AuthProvider.LOCAL).build());
    document = documentRepository.save(Document.builder()
        .user(user).type(DocumentType.RESUME)
        .s3Url("https://test.s3.ap-northeast-2.amazonaws.com/" + S3_KEY)
        .originalFilename("a.pdf").version(1).isActive(true).isRepresentative(false)
        .embedStatus(EmbedStatus.PENDING).uploadedAt(LocalDateTime.now()).build());
  }

  @AfterEach
  void tearDown() {
    analysisRepository.findByDocument(document).ifPresent(analysisRepository::delete);
    documentRepository.delete(document);
    userRepository.delete(user);
  }

  @Test
  @DisplayName("글과 조각을 저장하고 완료로 표시한다")
  void storesTextAndChunks() {
    extract();

    assertThat(reload().getEmbedStatus()).isEqualTo(EmbedStatus.DONE);
    assertThat(analysisRepository.findByDocument(document).map(DocumentAnalysis::getExtractedText))
        .hasValueSatisfying(text -> assertThat(text).contains("Kafka resume"));
    assertThat(aiServer.chunks.get(document.getId())).contains("Kafka resume");
  }

  @Test
  @DisplayName("S3와 AI 서버를 부르는 동안 DB 트랜잭션을 잡지 않는다")
  void callsExternalServersOutsideTransaction() {
    AtomicBoolean duringS3 = new AtomicBoolean(true);
    AtomicBoolean duringAiServer = new AtomicBoolean(true);
    byte[] pdf = pdf("Kafka resume");
    when(s3Client.getObject(any(GetObjectRequest.class))).thenAnswer(call -> {
      duringS3.set(TransactionSynchronizationManager.isActualTransactionActive());
      return stream(pdf);
    });
    aiServer.duringStore = () ->
        duringAiServer.set(TransactionSynchronizationManager.isActualTransactionActive());

    extract();

    assertThat(duringS3).isFalse();
    assertThat(duringAiServer).isFalse();
  }

  @Test
  @DisplayName("PDF를 읽는 중에 삭제하면 아무것도 남지 않는다")
  void deletedWhileReadingPdf() {
    byte[] pdf = pdf("Kafka resume");
    when(s3Client.getObject(any(GetObjectRequest.class))).thenAnswer(call -> {
      deleteFromAnotherThread();
      return stream(pdf);
    });

    extract();

    assertNothingRemains();
  }

  @Test
  @DisplayName("조각을 저장하는 중에 삭제하면 아무것도 남지 않는다")
  void deletedWhileStoringChunks() {
    aiServer.duringStore = this::deleteFromAnotherThread;

    extract();

    assertNothingRemains();
  }

  @Test
  @DisplayName("이미 삭제한 문서는 글과 조각을 저장하지 않는다")
  void deletedBeforeExtraction() {
    documentService.deleteDocument(user.getId(), document.getId());

    extract();

    assertNothingRemains();
  }

  @Test
  @DisplayName("PDF를 읽지 못하면 실패로 표시하고 조각을 저장하지 않는다")
  void marksFailedWhenPdfIsBroken() {
    when(s3Client.getObject(any(GetObjectRequest.class)))
        .thenAnswer(call -> stream("PDF가 아님".getBytes()));

    extract();

    assertThat(reload().getEmbedStatus()).isEqualTo(EmbedStatus.FAILED);
    assertThat(analysisRepository.findByDocument(document)).isEmpty();
    assertThat(aiServer.chunks).isEmpty();
  }

  @Test
  @DisplayName("삭제한 뒤 추출이 실패해도 삭제 상태를 유지한다")
  void staysDeletedWhenExtractionFails() {
    when(s3Client.getObject(any(GetObjectRequest.class))).thenAnswer(call -> {
      deleteFromAnotherThread();
      return stream("PDF가 아님".getBytes());
    });

    extract();

    assertNothingRemains();
  }

  @Test
  @DisplayName("PDF를 지우는 중에 추출이 조각을 저장해도 남지 않는다")
  void storedWhileDeletingPdf() {
    when(s3Client.deleteObject(any(DeleteObjectRequest.class))).thenAnswer(call -> {
      extract();
      return null;
    });

    documentService.deleteDocument(user.getId(), document.getId());

    assertNothingRemains();
  }

  @ParameterizedTest(name = "{0}번째 조각 삭제 직후")
  @ValueSource(ints = {1, 2})
  @DisplayName("조각을 지운 직후 추출이 조각을 저장해도 남지 않는다")
  void storedRightAfterChunkDelete(int nth) {
    AtomicInteger deletes = new AtomicInteger();
    aiServer.afterDelete = () -> {
      if (deletes.incrementAndGet() == nth) {
        extract();
      }
    };

    documentService.deleteDocument(user.getId(), document.getId());

    assertThat(deletes).hasValueGreaterThanOrEqualTo(nth);
    assertNothingRemains();
  }

  @Test
  @DisplayName("추출 뒤 남은 조각을 지우지 못한 것을 추출 실패로 기록하지 않는다")
  void doesNotReportLeftoverChunksAsExtractionFailure(CapturedOutput output) {
    aiServer.duringStore = () -> {
      deleteFromAnotherThread();
      aiServer.failsToDelete = true;
    };

    extract();

    assertThat(output).containsPattern("ERROR.*문서 삭제는 완료.*조각이 남았을 수 있음.*documentId="
        + document.getId());
    assertThat(output).doesNotContain("PDF 텍스트 추출 실패 documentId=" + document.getId());
  }

  private void extract() {
    ThreadPoolTaskExecutor pool = (ThreadPoolTaskExecutor) executor;
    long before = pool.getThreadPoolExecutor().getCompletedTaskCount();
    extractionService.extractAsync(document.getId(), S3_KEY);
    await().atMost(Duration.ofSeconds(20))
        .until(() -> pool.getThreadPoolExecutor().getCompletedTaskCount() > before);
  }

  // 추출 스레드의 트랜잭션에 섞이지 않게 실제 요청처럼 다른 스레드에서 지운다
  private void deleteFromAnotherThread() {
    CompletableFuture.runAsync(
        () -> documentService.deleteDocument(user.getId(), document.getId())).join();
  }

  private void assertNothingRemains() {
    assertThat(reload().getDeletedAt()).as("삭제 표시").isNotNull();
    assertThat(analysisRepository.findByDocument(document)).as("전체 글").isEmpty();
    assertThat(aiServer.chunks).as("조각").isEmpty();
  }

  private Document reload() {
    return documentRepository.findById(document.getId()).orElseThrow();
  }

  private static ResponseInputStream<GetObjectResponse> stream(byte[] bytes) {
    return new ResponseInputStream<>(GetObjectResponse.builder().build(),
        AbortableInputStream.create(new ByteArrayInputStream(bytes)));
  }

  private static byte[] pdf(String text) {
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
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
    return out.toByteArray();
  }

  // 남은 조각을 확인할 수 있도록 저장과 삭제를 메모리에 반영하는 AI 서버
  static class FakeAiServer extends AiServerClient {
    private final Map<Long, String> chunks = new ConcurrentHashMap<>();
    private Runnable duringStore = () -> { };
    private Runnable afterDelete = () -> { };
    private volatile boolean failsToDelete;

    FakeAiServer() {
      super(null, null);
    }

    void clear() {
      chunks.clear();
      duringStore = () -> { };
      afterDelete = () -> { };
      failsToDelete = false;
    }

    @Override
    public void storeDocument(String userId, Long documentId, String text, String docType) {
      duringStore.run();
      chunks.put(documentId, text);
    }

    @Override
    public void deleteDocument(String userId, Long documentId) {
      if (failsToDelete) {
        throw CustomException.of(ErrorCode.DOCUMENT_DELETE_FAILED);
      }
      chunks.remove(documentId);
      afterDelete.run();
    }
  }

  @TestConfiguration
  static class AiServerConfig {
    @Bean
    @Primary
    FakeAiServer fakeAiServer() {
      return new FakeAiServer();
    }
  }
}
