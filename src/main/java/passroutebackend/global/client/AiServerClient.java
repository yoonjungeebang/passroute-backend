package passroutebackend.global.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import passroutebackend.global.exception.CustomException;
import passroutebackend.global.exception.ErrorCode;
import passroutebackend.interview.dto.request.FollowUpRequest;
import passroutebackend.interview.dto.response.FollowUpResponse;
import passroutebackend.debate.dto.ai.request.DebateClosingRequest;
import passroutebackend.debate.dto.ai.response.DebateClosingResponse;
import passroutebackend.debate.dto.ai.request.DebateOpeningRequest;
import passroutebackend.debate.dto.ai.response.DebateOpeningResponse;
import passroutebackend.debate.dto.ai.request.DebateRebuttalRequest;
import passroutebackend.debate.dto.ai.response.DebateRebuttalResponse;
import passroutebackend.debate.dto.ai.request.DebateReportRequest;
import passroutebackend.debate.dto.ai.response.DebateReportResponse;
import passroutebackend.debate.dto.ai.request.DebateSessionSummaryRequest;
import passroutebackend.debate.dto.ai.response.DebateSessionSummaryResponse;
import passroutebackend.debate.dto.ai.request.DebateTurnEvalRequest;
import passroutebackend.debate.dto.ai.response.DebateTurnEvalResponse;
import passroutebackend.debate.dto.ai.request.InterviewerClosingRequest;
import passroutebackend.debate.dto.ai.response.InterviewerClosingResponse;
import passroutebackend.debate.dto.ai.request.InterviewerCueRequest;
import passroutebackend.debate.dto.ai.response.InterviewerCueResponse;
import passroutebackend.debate.dto.ai.request.InterviewerOpeningRequest;
import passroutebackend.debate.dto.ai.response.InterviewerOpeningResponse;
import passroutebackend.debate.dto.ai.request.TopicDetailAiRequest;
import passroutebackend.debate.dto.ai.response.TopicDetailAiResponse;
import passroutebackend.debate.dto.ai.request.TopicSuggestAiRequest;
import passroutebackend.debate.dto.ai.response.TopicSuggestAiResponse;
import passroutebackend.report.dto.ai.request.QuestionEvaluationRequest;
import passroutebackend.report.dto.ai.response.QuestionEvaluationResponse;
import passroutebackend.report.dto.ai.request.StarEvaluationRequest;
import passroutebackend.report.dto.ai.response.StarEvaluationResponse;
import passroutebackend.interview.dto.ai.request.DocumentStoreRequest;
import passroutebackend.interview.dto.ai.request.QuestionGenerateRequest;
import passroutebackend.interview.dto.ai.response.QuestionGenerateResponse;
import passroutebackend.report.dto.ai.request.ReportGenerationRequest;
import passroutebackend.report.dto.ai.response.ReportGenerationResponse;
import passroutebackend.report.dto.ai.response.SelfIntroSummaryAiResponse;
import passroutebackend.report.dto.ai.request.SelfIntroSummaryRequest;
import passroutebackend.report.dto.ai.request.SessionSummaryRequest;
import passroutebackend.report.dto.ai.response.SessionSummaryResponse;
import passroutebackend.interview.dto.response.VoiceAnalysisResponse;

@Slf4j
@Component
public class AiServerClient {

  private final RestClient aiServerRestClient;
  private final RestClient debateAiServerRestClient;

  public AiServerClient(
      RestClient aiServerRestClient,
      @Qualifier("debateAiServerRestClient") RestClient debateAiServerRestClient) {
    this.aiServerRestClient = aiServerRestClient;
    this.debateAiServerRestClient = debateAiServerRestClient;
  }

  public void storeDocument(String userId, Long documentId, String text, String docType) {
    try {
      aiServerRestClient.post()
          .uri("/resume/documents/store")
          .contentType(MediaType.APPLICATION_JSON)
          .body(new DocumentStoreRequest(userId, documentId, text, docType))
          .retrieve()
          .toBodilessEntity();
    } catch (Exception e) {
      log.warn("AI 서버 문서 저장 실패 userId={}, documentId={}, docType={}: {}",
          userId, documentId, docType, e.getMessage());
    }
  }

  // 조각이 남았는데 삭제된 것으로 보이지 않도록 실패를 호출한 쪽에 알린다.
  // 실패의 의미가 호출한 상황마다 달라 로그도 호출한 쪽에서 남긴다.
  public void deleteDocument(String userId, Long documentId) {
    try {
      aiServerRestClient.delete()
          .uri("/resume/documents/{documentId}?user_id={userId}", documentId, userId)
          .retrieve()
          .toBodilessEntity();
    } catch (Exception e) {
      throw CustomException.of(ErrorCode.DOCUMENT_DELETE_FAILED, e);
    }
  }

  // 문서를 삭제한 뒤 추출이 늦게 저장했을 수 있는 조각을 지운다.
  // 문서가 목록에서 사라져 사용자가 다시 시도할 수 없으므로, 실패는 확인할 수 있게 로그로 남긴다.
  public void deleteLeftoverChunks(String userId, Long documentId) {
    try {
      deleteDocument(userId, documentId);
    } catch (CustomException e) {
      log.error("문서 삭제는 완료, AI 서버에 조각이 남았을 수 있음 userId={}, documentId={}",
          userId, documentId, e);
    }
  }

  public QuestionGenerateResponse generateQuestions(QuestionGenerateRequest request) {
    try {
      QuestionGenerateResponse response = aiServerRestClient.post()
          .uri("/api/questions/generate")
          .contentType(MediaType.APPLICATION_JSON)
          .body(request)
          .retrieve()
          .body(QuestionGenerateResponse.class);

      if (response == null || response.getQuestions() == null || response.getQuestions().isEmpty()) {
        throw CustomException.of(ErrorCode.AI_SERVER_ERROR);
      }
      return response;
    } catch (CustomException e) {
      throw e;
    } catch (Exception e) {
      log.error("AI 서버 질문 생성 실패: {}", e.getMessage());
      throw CustomException.of(ErrorCode.AI_SERVER_ERROR);
    }
  }

  public FollowUpResponse requestFollowUp(FollowUpRequest request) {
    try {
      FollowUpResponse response = aiServerRestClient.post()
          .uri("/api/follow-up")
          .contentType(MediaType.APPLICATION_JSON)
          .body(request)
          .retrieve()
          .body(FollowUpResponse.class);

      return response != null ? response : FollowUpResponse.noFollowUp();
    } catch (Exception e) {
      log.warn("AI 서버 호출 실패, 꼬리질문 없이 진행합니다: {}", e.getMessage());
      return FollowUpResponse.noFollowUp();
    }
  }

  public QuestionEvaluationResponse evaluateQuestion(QuestionEvaluationRequest request) {
    return aiServerRestClient.post()
        .uri("/evaluate/question")
        .contentType(MediaType.APPLICATION_JSON)
        .body(request)
        .retrieve()
        .body(QuestionEvaluationResponse.class);
  }

  public StarEvaluationResponse evaluateStar(StarEvaluationRequest request) {
    return aiServerRestClient.post()
        .uri("/evaluate/star")
        .contentType(MediaType.APPLICATION_JSON)
        .body(request)
        .retrieve()
        .body(StarEvaluationResponse.class);
  }

  public SessionSummaryResponse sessionSummary(SessionSummaryRequest request) {
    return aiServerRestClient.post()
        .uri("/evaluate/session-summary")
        .contentType(MediaType.APPLICATION_JSON)
        .body(request)
        .retrieve()
        .body(SessionSummaryResponse.class);
  }

  // 음성 분석 통계 조회 (실패 시 null 반환 → 리포트 본문 흐름 격리)
  public VoiceAnalysisResponse getVoiceAnalysis(Long sessionId) {
    try {
      return aiServerRestClient.post()
          .uri("/interview/{sessionId}/end", sessionId)
          .retrieve()
          .body(VoiceAnalysisResponse.class);
    } catch (RestClientResponseException e) {
      log.warn("AI 서버 음성 분석 통계 조회 실패, sessionId={}, status={}, body={}",
          sessionId, e.getStatusCode(), e.getResponseBodyAsString());
      return null;
    } catch (Exception e) {
      log.warn("AI 서버 음성 분석 통계 조회 실패, sessionId={}, error={}", sessionId, e.getMessage());
      return null;
    }
  }

  public ReportGenerationResponse generateReport(ReportGenerationRequest request) {
    return aiServerRestClient.post()
        .uri("/report/generate")
        .contentType(MediaType.APPLICATION_JSON)
        .body(request)
        .retrieve()
        .body(ReportGenerationResponse.class);
  }

  // 자소서별 AI 종합 피드백 (best-effort: 실패 시 null → 리포트 본문 흐름 격리)
  public SelfIntroSummaryAiResponse generateSelfIntroSummary(SelfIntroSummaryRequest request) {
    try {
      return aiServerRestClient.post()
          .uri("/report/self-intro/generate")
          .contentType(MediaType.APPLICATION_JSON)
          .body(request)
          .retrieve()
          .body(SelfIntroSummaryAiResponse.class);
    } catch (Exception e) {
      log.warn("자소서 AI 종합 피드백 생성 실패, 폴백 사용: {}", e.getMessage());
      return null;
    }
  }

  // ── 토론 면접 (debateAiServerRestClient 사용, timeout 180s) ─────────────────

  public InterviewerOpeningResponse generateInterviewerOpening(InterviewerOpeningRequest request) {
    return callDebateApi("/debate/interviewer-opening", request, InterviewerOpeningResponse.class,
        "면접관 오프닝 생성");
  }

  public DebateOpeningResponse generateDebateOpening(DebateOpeningRequest request) {
    return callDebateApi("/debate/opening", request, DebateOpeningResponse.class,
        "AI 경쟁자 입론 생성");
  }

  public DebateRebuttalResponse generateDebateRebuttal(DebateRebuttalRequest request) {
    return callDebateApi("/debate/rebuttal", request, DebateRebuttalResponse.class,
        "AI 경쟁자 반박 생성");
  }

  public DebateClosingResponse generateDebateClosing(DebateClosingRequest request) {
    return callDebateApi("/debate/closing", request, DebateClosingResponse.class,
        "AI 경쟁자 마무리 생성");
  }

  public InterviewerClosingResponse generateInterviewerClosing(InterviewerClosingRequest request) {
    return callDebateApi("/debate/interviewer-closing", request, InterviewerClosingResponse.class,
        "면접관 마무리 생성");
  }

  public InterviewerCueResponse generateInterviewerCue(InterviewerCueRequest request) {
    return callDebateApi("/debate/interviewer-cue", request, InterviewerCueResponse.class,
        "면접관 진행 cue 생성");
  }

  public DebateTurnEvalResponse evaluateDebateTurn(DebateTurnEvalRequest request) {
    return callDebateApi("/evaluate/debate-turn", request, DebateTurnEvalResponse.class,
        "토론 사용자 턴 평가");
  }

  public DebateSessionSummaryResponse generateDebateSessionSummary(DebateSessionSummaryRequest request) {
    return callDebateApi("/debate/session-summary", request, DebateSessionSummaryResponse.class,
        "토론 세션 요약");
  }

  public DebateReportResponse generateDebateReport(DebateReportRequest request) {
    return callDebateApi("/report/debate/generate", request, DebateReportResponse.class,
        "토론 리포트 생성");
  }

  // 크롤링 뉴스 기반 토론 주제 추천/생성
  public TopicSuggestAiResponse suggestDebateTopics(TopicSuggestAiRequest request) {
    return callDebateApi("/debate/topics/suggest", request, TopicSuggestAiResponse.class,
        "토론 주제 후보 추천");
  }

  public TopicDetailAiResponse generateDebateTopicDetail(TopicDetailAiRequest request) {
    return callDebateApi("/debate/topics/detail", request, TopicDetailAiResponse.class,
        "토론 주제 상세 생성");
  }

  private <T, R> R callDebateApi(String uri, T request, Class<R> responseType, String actionName) {
    try {
      R response = debateAiServerRestClient.post()
          .uri(uri)
          .contentType(MediaType.APPLICATION_JSON)
          .body(request)
          .retrieve()
          .body(responseType);
      if (response == null) {
        log.error("AI 서버 {} 응답이 null, uri={}", actionName, uri);
        throw CustomException.of(ErrorCode.AI_SERVER_ERROR);
      }
      return response;
    } catch (CustomException e) {
      throw e;
    } catch (RestClientResponseException e) {
      log.error("AI 서버 {} 실패, uri={}, status={}, body={}",
          actionName, uri, e.getStatusCode(), e.getResponseBodyAsString());
      throw CustomException.of(ErrorCode.AI_SERVER_ERROR);
    } catch (Exception e) {
      log.error("AI 서버 {} 실패, uri={}, error={}", actionName, uri, e.getMessage());
      throw CustomException.of(ErrorCode.AI_SERVER_ERROR);
    }
  }
}
