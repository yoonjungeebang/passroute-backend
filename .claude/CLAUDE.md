# passroute-backend

Java 21, Spring Boot 백엔드.

## 명령
- 테스트: `./gradlew test`
- 린트: `./gradlew checkstyleMain checkstyleTest`
- 실행: `./gradlew bootRun`. 기본 `dev` 프로필은 시작할 때 테이블을 지우고 다시 만든다(`ddl-auto: create`). `DEV_DB_URL`이 로컬 DB인지 먼저 확인한다.

## 규칙
- 도메인별 패키지(`auth`, `interview`, `debate` 등) 안에서 `controller`, `service`, `repository`, `entity`, `dto`로 나눈다. 여러 도메인이 쓰는 코드는 `global`에 둔다.
- 컨트롤러는 `ApiResponse`로 감싼 DTO를 반환한다. 엔티티를 직접 반환하면 응답 스펙이 DB 구조에 묶인다. SSE는 예외로 `SseEmitter`를 반환한다.
- 비즈니스 예외는 `CustomException`과 `ErrorCode`로 던진다. `GlobalExceptionHandler`가 응답으로 바꾼다.
- AI 서버 호출은 `AiServerClient`를 쓰고, 트랜잭션 밖에서 한다. 응답이 늦으면 DB 커넥션을 오래 점유하기 때문이다. `DocumentExtractionService`는 아직 이 규칙을 지키지 않으므로 따라 쓰지 않는다.
- 비동기 작업에서 쓸 지연 로딩 데이터는 트랜잭션 안에서 단순 데이터로 바꿔 넘긴다.

## 완료 기준
- 테스트와 checkstyle이 통과해야 완료다.
- 기존 테스트를 삭제하거나 완화해서 통과시키지 않는다. 테스트 추가는 괜찮다.
- 버그는 재현하는 실패 테스트를 먼저 작성하고, 실패를 확인한 뒤 최소한으로 고친다.

## 테스트 작성
- 호출 여부보다 결과를 검증한다. 구현을 일부러 망가뜨렸을 때 실패해야 쓸모 있는 테스트다.
- 정상 경로 하나만 쓰지 않고 경계값, 잘못된 입력, 권한 없음, 중복 요청을 먼저 따져 본다.
- Mock은 외부 API처럼 직접 띄울 수 없는 것에만 쓴다.
- 동시성 테스트에는 `@Transactional`을 붙이지 않는다. 다른 스레드가 커밋 전 데이터를 볼 수 없기 때문이다. 데이터는 테스트가 끝난 뒤 직접 정리한다.

## CI/CD
- CI(`ci.yml`)는 `main`·`develop` 푸시와 PR에서 자동으로 실행된다.
- CD(`cd.yml`)는 수동으로 실행한다. 사용자가 요청하지 않으면 실행하지 않는다.
- CD는 같은 커밋의 성공한 CI가 만든 JAR를 배포한다. JAR 보관 기간(3일)이 지났으면 CI를 다시 실행한다.

## 커밋
- 형식: `타입: 요약` (feat, fix, refactor, docs, test, chore, build, ci). 요약은 한국어로 쓴다.
- 본문 없이 제목 한 줄, 50자 이내. `Co-Authored-By` 줄과 em dash(—)는 넣지 않는다.

## 이슈와 PR
- 이슈를 먼저 만들고, 브랜치 이름은 `타입/#이슈번호`로 짓는다. (예: `fix/#8`)
- `.github/`의 템플릿을 따른다. 안내 문구는 지우고, 쓸 것이 없는 "(선택)" 항목은 뺀다.
- 라벨은 `bug`, `feature`, `refactor`, `docs`, `test`, `infra` 중에서 고른다.
- 이슈에는 무엇을 왜 하는지 배경 위주로 간단히 쓴다.
- PR에는 무엇을 바꿨고 왜 그렇게 설계했는지 쓴다. base는 `develop`이고 관련 이슈는 `Closes #번호`로 연결한다.

## 보안
- 비밀값, 계정 ID, 서버 주소, 개인 경로를 코드·문서·커밋에 넣지 않는다. 이 레포는 공개되어 있다.
- 개인 설정은 git에서 제외된 `CLAUDE.local.md`와 `.claude/settings.local.json`에 둔다.
