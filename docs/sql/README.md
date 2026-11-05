# docs/sql — 참고용 DDL

앱은 기동 시 스키마 버전 체크·마이그레이션·테이블/프로시저 생성을 하지 않는다(조회 전용
`DbSchemaStartupChecker`가 누락만 로그로 알린다). 이 폴더의 SQL은 DBA가 수동 적용하는 참고용이며,
파일명의 V번호는 과거 Flyway 이력의 흔적일 뿐 자동 실행되지 않는다. 신규 DB는 V1부터 순서대로 적용한다. 저장 프로시저/함수는 `routines.sql`(IF NOT EXISTS, 없는 것만 생성)로 적용한다.
