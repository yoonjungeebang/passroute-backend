package passroutebackend.document.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import passroutebackend.document.entity.Document;
import passroutebackend.document.entity.Document.EmbedStatus;
import passroutebackend.document.entity.DocumentAnalysis;
import passroutebackend.document.repository.DocumentAnalysisRepository;
import passroutebackend.document.repository.DocumentRepository;
import passroutebackend.global.exception.CustomException;
import passroutebackend.global.exception.ErrorCode;

import java.time.LocalDateTime;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class DocumentTransactionService {

    private final DocumentRepository documentRepository;
    private final DocumentAnalysisRepository documentAnalysisRepository;

    // 추출한 글을 지우고 문서를 삭제 상태로 바꾼다
    @Transactional
    public void deleteDocument(Long documentId) {
        Document document = documentRepository.findByIdForUpdate(documentId)
                .orElseThrow(() -> CustomException.of(ErrorCode.DOCUMENT_NOT_FOUND));

        documentAnalysisRepository.findByDocument(document)
                .ifPresent(documentAnalysisRepository::delete);
        document.delete();
    }

    // 추출한 글을 저장하고 완료로 표시한다. 그 사이 삭제된 문서면 저장하지 않는다
    @Transactional
    public Optional<ExtractedDocument> saveExtractedText(Long documentId, String extractedText) {
        return findActiveForUpdate(documentId).map(document -> {
            documentAnalysisRepository.save(
                    new DocumentAnalysis(document, extractedText, LocalDateTime.now()));
            document.updateEmbedStatus(EmbedStatus.DONE);
            return new ExtractedDocument(
                    document.getUser().getId().toString(), document.getType().name().toLowerCase());
        });
    }

    @Transactional
    public void markExtractionFailed(Long documentId) {
        findActiveForUpdate(documentId)
                .ifPresent(document -> document.updateEmbedStatus(EmbedStatus.FAILED));
    }

    @Transactional(readOnly = true)
    public boolean isDeleted(Long documentId) {
        return documentRepository.findById(documentId)
                .map(document -> document.getDeletedAt() != null)
                .orElse(true);
    }

    private Optional<Document> findActiveForUpdate(Long documentId) {
        return documentRepository.findByIdForUpdate(documentId)
                .filter(document -> document.getDeletedAt() == null);
    }

    public record ExtractedDocument(String userId, String docType) {
    }
}
