package passroutebackend.document.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import passroutebackend.document.entity.Document;
import passroutebackend.document.entity.Document.DocumentType;

import java.util.List;
import java.util.Optional;

public interface DocumentRepository extends JpaRepository<Document, Long> {

    // 추출과 삭제가 같은 문서를 동시에 바꾸지 않도록 행을 잠그고 조회
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM Document d WHERE d.id = :id")
    Optional<Document> findByIdForUpdate(@Param("id") Long id);

    // 유저의 타입별 파일 목록 조회 (삭제 안 된 것만)
    List<Document> findByUserIdAndTypeAndDeletedAtIsNull(Long userId, DocumentType type);

    // 유저의 타입별 대표 파일 조회
    Optional<Document> findByUserIdAndTypeAndIsRepresentativeTrueAndDeletedAtIsNull(Long userId, DocumentType type);
}