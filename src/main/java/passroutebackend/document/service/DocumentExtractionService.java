package passroutebackend.document.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import passroutebackend.document.service.DocumentTransactionService.ExtractedDocument;
import passroutebackend.global.client.AiServerClient;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import java.io.IOException;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentExtractionService {

    private final S3Client s3Client;
    private final DocumentTransactionService documentTransactionService;
    private final AiServerClient aiServerClient;

    @Value("${cloud.aws.s3.bucket}")
    private String bucket;

    // S3와 AI 서버를 부르는 동안 DB 커넥션을 잡지 않도록 저장할 때만 트랜잭션을 연다.
    // 그 사이에 문서가 삭제될 수 있어, 저장할 때와 조각을 보낸 뒤에 삭제 여부를 확인한다.
    @Async("documentExtractorExecutor")
    public void extractAsync(Long documentId, String s3Key) {
        log.info("PDF 텍스트 추출 시작 documentId={}", documentId);

        try {
            String extractedText = readPdf(s3Key);

            ExtractedDocument saved = documentTransactionService
                .saveExtractedText(documentId, extractedText).orElse(null);
            if (saved == null) {
                log.info("문서가 없거나 삭제되어 추출한 글을 저장하지 않음 documentId={}", documentId);
                return;
            }
            log.info("PDF 텍스트 추출 완료 documentId={}, 길이={}", documentId, extractedText.length());

            aiServerClient.storeDocument(saved.userId(), documentId, extractedText, saved.docType());
            if (documentTransactionService.isDeleted(documentId)) {
                aiServerClient.deleteLeftoverChunks(saved.userId(), documentId);
            }
        } catch (Exception e) {
            log.error("PDF 텍스트 추출 실패 documentId={}", documentId, e);
            documentTransactionService.markExtractionFailed(documentId);
        }
    }

    private String readPdf(String s3Key) throws IOException {
        GetObjectRequest request = GetObjectRequest.builder()
            .bucket(bucket)
            .key(s3Key)
            .build();

        try (ResponseInputStream<GetObjectResponse> s3Object = s3Client.getObject(request);
             PDDocument pdDocument = PDDocument.load(s3Object)) {
            return new PDFTextStripper().getText(pdDocument);
        }
    }
}
