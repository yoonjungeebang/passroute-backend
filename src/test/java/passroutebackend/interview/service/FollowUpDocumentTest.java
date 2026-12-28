package passroutebackend.interview.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import passroutebackend.document.entity.Document;
import passroutebackend.document.entity.Document.DocumentType;
import passroutebackend.document.entity.Document.EmbedStatus;
import passroutebackend.document.repository.DocumentRepository;
import passroutebackend.global.config.S3TestConfig;
import passroutebackend.global.type.Difficulty;
import passroutebackend.interview.dto.request.AnswerSubmitRequest;
import passroutebackend.interview.entity.InterviewFormat;
import passroutebackend.interview.entity.InterviewQuestion;
import passroutebackend.interview.entity.InterviewRoom;
import passroutebackend.interview.entity.InterviewSession;
import passroutebackend.interview.entity.InterviewType;
import passroutebackend.interview.entity.RoomStatus;
import passroutebackend.interview.entity.SessionStatus;
import passroutebackend.interview.repository.InterviewQuestionRepository;
import passroutebackend.interview.repository.InterviewRoomRepository;
import passroutebackend.interview.repository.InterviewSessionRepository;
import passroutebackend.user.entity.AuthProvider;
import passroutebackend.user.entity.User;
import passroutebackend.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Import(S3TestConfig.class)
@DisplayName("꼬리질문 요청에 담는 문서 ID")
class FollowUpDocumentTest {

  @Autowired private FollowUpTransactionService service;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private UserRepository userRepository;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private InterviewRoomRepository roomRepository;
  @Autowired private InterviewSessionRepository sessionRepository;
  @Autowired private InterviewQuestionRepository questionRepository;
  @MockBean private RedisTemplate<String, String> redisTemplate;

  private User user;

  @BeforeEach
  void setUp() {
    user = saveUser("a@test.com");
  }

  @Test
  @DisplayName("대표 문서가 아니어도 면접에서 고른 문서를 보낸다")
  void sendsSelectedDocuments() {
    Long resume = saveDocument(user, DocumentType.RESUME, false);
    saveDocument(user, DocumentType.RESUME, true);
    Long firstPortfolio = saveDocument(user, DocumentType.PORTFOLIO, false);
    saveDocument(user, DocumentType.PORTFOLIO, true);

    assertThat(requestedDocumentIds(resume, firstPortfolio))
        .containsExactlyInAnyOrder(resume, firstPortfolio);
  }

  @Test
  @DisplayName("고르지 않았으면 대표 문서를 보낸다")
  void fallsBackToRepresentative() {
    saveDocument(user, DocumentType.RESUME, false);
    Long resume = saveDocument(user, DocumentType.RESUME, true);
    Long portfolio = saveDocument(user, DocumentType.PORTFOLIO, true);

    assertThat(requestedDocumentIds(null, null)).containsExactlyInAnyOrder(resume, portfolio);
  }

  @Test
  @DisplayName("하나만 골랐으면 나머지 종류만 대표 문서를 쓴다")
  void mixesSelectedAndRepresentative() {
    Long resume = saveDocument(user, DocumentType.RESUME, true);
    saveDocument(user, DocumentType.PORTFOLIO, true);
    Long portfolio = saveDocument(user, DocumentType.PORTFOLIO, false);

    assertThat(requestedDocumentIds(null, portfolio)).containsExactlyInAnyOrder(resume, portfolio);
  }

  @Test
  @DisplayName("쓸 문서가 없으면 빈 목록을 보낸다")
  void sendsEmptyListWithoutDocuments() {
    saveDocument(user, DocumentType.RESUME, false);

    assertThat(requestedDocumentIds(null, null)).isEmpty();
  }

  @Test
  @DisplayName("삭제된 대표 문서와 다른 사용자의 대표 문서는 보내지 않는다")
  void ignoresDeletedAndOtherUsersDocuments() {
    Long deleted = saveDocument(user, DocumentType.RESUME, true);
    documentRepository.findById(deleted).orElseThrow().delete();
    saveDocument(saveUser("b@test.com"), DocumentType.PORTFOLIO, true);

    assertThat(requestedDocumentIds(null, null)).isEmpty();
  }

  /** AI 서버로 나가는 JSON에서 document_ids를 읽는다. */
  private List<Long> requestedDocumentIds(Long resumeId, Long portfolioId) {
    InterviewRoom room = roomRepository.save(InterviewRoom.builder()
        .userId(user.getId())
        .resumeId(resumeId)
        .portfolioId(portfolioId)
        .interviewType(InterviewType.TECHNICAL)
        .interviewFormat(InterviewFormat.ONE_ON_ONE)
        .interviewMode("PRACTICE")
        .interviewCount(1)
        .difficulty(Difficulty.NORMAL)
        .pressureLevel(1)
        .followupCount(1)
        .status(RoomStatus.IN_PROGRESS)
        .build());
    InterviewSession session = sessionRepository.save(InterviewSession.builder()
        .interviewRoom(room)
        .sessionNumber(1)
        .status(SessionStatus.IN_PROGRESS)
        .build());
    InterviewQuestion question = questionRepository.save(InterviewQuestion.builder()
        .session(session)
        .setNumber(1)
        .questionText("Kafka를 사용한 경험은?")
        .questionOrder(0)
        .followUp(false)
        .build());

    JsonNode ids = objectMapper.valueToTree(service.saveAnswerAndBuildRequest(
        new AnswerSubmitRequest(question.getId(), "Kafka를 썼습니다.", null, null, null, null)))
        .path("document_ids");
    assertThat(ids.isArray()).as("document_ids가 배열로 있어야 한다").isTrue();
    return StreamSupport.stream(ids.spliterator(), false).map(JsonNode::asLong).toList();
  }

  private User saveUser(String email) {
    return userRepository.save(User.builder()
        .email(email)
        .name("테스트")
        .provider(AuthProvider.LOCAL)
        .build());
  }

  private Long saveDocument(User owner, DocumentType type, boolean representative) {
    return documentRepository.save(Document.builder()
        .user(owner)
        .type(type)
        .s3Url("https://test.s3.ap-northeast-2.amazonaws.com/a.pdf")
        .originalFilename("a.pdf")
        .version(1)
        .isActive(true)
        .isRepresentative(representative)
        .embedStatus(EmbedStatus.DONE)
        .uploadedAt(LocalDateTime.now())
        .build()).getId();
  }
}
