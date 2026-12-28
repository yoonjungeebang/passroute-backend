package passroutebackend.interview.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import passroutebackend.document.entity.Document;
import passroutebackend.document.entity.Document.DocumentType;
import passroutebackend.document.repository.DocumentRepository;
import passroutebackend.global.exception.CustomException;
import passroutebackend.global.exception.ErrorCode;
import passroutebackend.interview.dto.request.AnswerSubmitRequest;
import passroutebackend.interview.dto.request.FollowUpRequest;
import passroutebackend.interview.dto.ai.common.QATurn;
import passroutebackend.interview.entity.CsTopic;
import passroutebackend.interview.entity.InterviewAnswer;
import passroutebackend.interview.entity.InterviewQuestion;
import passroutebackend.interview.entity.InterviewRoom;
import passroutebackend.interview.entity.InterviewSession;
import passroutebackend.interview.repository.InterviewAnswerRepository;
import passroutebackend.interview.repository.InterviewQuestionRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
@Transactional
public class FollowUpTransactionService {

  private static final List<String> SKIP_KEYWORDS = List.of(
      "자기소개", "본인 소개",
      "지원 동기", "지원동기", "왜 지원",
      "마지막으로 하고 싶은", "마지막 한마디",
      "입사 후 포부",
      "장점", "단점", "장단점"
  );

  private final InterviewQuestionRepository questionRepository;
  private final InterviewAnswerRepository answerRepository;
  private final DocumentRepository documentRepository;

  public FollowUpRequest saveAnswerAndBuildRequest(AnswerSubmitRequest request) {
    InterviewQuestion question = questionRepository.findById(request.getQuestionId())
        .orElseThrow(() -> CustomException.of(ErrorCode.QUESTION_NOT_FOUND));

    if (answerRepository.findByQuestion(question).isPresent()) {
      throw CustomException.of(ErrorCode.ANSWER_ALREADY_EXISTS);
    }

    InterviewAnswer answer = InterviewAnswer.builder()
        .question(question)
        .answerText(request.getAnswerText())
        .build();
    if (request.getVideoUrl() != null) {
      answer.updateVideoClip(request.getVideoUrl(), request.getClipScore(), request.getClipReason());
    }
    answerRepository.save(answer);

    InterviewSession session = question.getSession();
    InterviewRoom room = session.getInterviewRoom();

    if (room.getFollowupCount() == 0) {
      return null;
    }

    int setNumber = question.getSetNumber();

    List<InterviewQuestion> questions =
        questionRepository.findBySessionAndSetNumberOrderByQuestionOrderAsc(session, setNumber);

    String originalQuestionText = findOriginalQuestionText(questions);

    if (shouldSkipFollowUp(originalQuestionText)) {
      return null;
    }

    long totalFollowUps = questionRepository.countBySessionAndFollowUpTrue(session);
    if (totalFollowUps >= room.getFollowupCount()) {
      return null;
    }

    List<QATurn> conversation = buildConversation(questions);

    return new FollowUpRequest(
        room.getInterviewType().getValue(),
        room.getDifficulty().getValue(),
        conversation,
        room.getUserId(),
        findDocumentIds(room),
        room.getAiInterviewer()
    );
  }

  public InterviewQuestion saveFollowUpQuestion(Long questionId, String followUpQuestionText,
      String audioUrl) {
    InterviewQuestion question = questionRepository.findById(questionId)
        .orElseThrow(() -> CustomException.of(ErrorCode.QUESTION_NOT_FOUND));

    InterviewSession session = question.getSession();
    InterviewRoom room = session.getInterviewRoom();

    long totalFollowUps = questionRepository.countBySessionAndFollowUpTrue(session);
    if (totalFollowUps >= room.getFollowupCount()) {
      return null;
    }

    int setNumber = question.getSetNumber();

    List<InterviewQuestion> questions =
        questionRepository.findBySessionAndSetNumberOrderByQuestionOrderAsc(session, setNumber);
    int nextOrder = questions.size();

    CsTopic csTopic = questions.stream()
        .filter(q -> !q.isFollowUp())
        .findFirst()
        .map(InterviewQuestion::getCsTopic)
        .orElse(null);

    InterviewQuestion followUpQuestion = InterviewQuestion.builder()
        .session(session)
        .setNumber(setNumber)
        .questionText(followUpQuestionText)
        .questionOrder(nextOrder)
        .followUp(true)
        .audioUrl(audioUrl)
        .csTopic(csTopic)
        .build();
    return questionRepository.save(followUpQuestion);
  }

  /** 면접에서 고른 문서를 쓰고, 고르지 않은 종류는 첫 질문을 만들 때처럼 대표 문서를 쓴다. */
  private List<Long> findDocumentIds(InterviewRoom room) {
    return Stream.of(
            selectedOrRepresentative(room.getResumeId(), room.getUserId(), DocumentType.RESUME),
            selectedOrRepresentative(room.getPortfolioId(), room.getUserId(), DocumentType.PORTFOLIO))
        .flatMap(Optional::stream)
        .toList();
  }

  private Optional<Long> selectedOrRepresentative(Long documentId, Long userId, DocumentType type) {
    if (documentId != null) {
      return Optional.of(documentId);
    }
    return documentRepository
        .findByUserIdAndTypeAndIsRepresentativeTrueAndDeletedAtIsNull(userId, type)
        .map(Document::getId);
  }

  private String findOriginalQuestionText(List<InterviewQuestion> questions) {
    return questions.stream()
        .filter(q -> !q.isFollowUp())
        .findFirst()
        .map(InterviewQuestion::getQuestionText)
        .orElse("");
  }

  private boolean shouldSkipFollowUp(String questionText) {
    return SKIP_KEYWORDS.stream()
        .anyMatch(questionText::contains);
  }


  private List<QATurn> buildConversation(List<InterviewQuestion> questions) {
    Map<Long, InterviewAnswer> answerMap = answerRepository.findByQuestionIn(questions).stream()
        .collect(Collectors.toMap(a -> a.getQuestion().getId(), Function.identity()));

    List<QATurn> conversation = new ArrayList<>();
    for (InterviewQuestion q : questions) {
      InterviewAnswer answer = answerMap.get(q.getId());
      String answerText = answer != null ? answer.getAnswerText() : "";
      conversation.add(new QATurn(q.getQuestionText(), answerText));
    }
    return conversation;
  }
}
