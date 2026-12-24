// securance-app: server+scheduler+web+domain을 조립해 기동하는 유일한 실행 모듈(계획서 1/7절).
// 다른 모듈과 동일하게 io.spring.dependency-management 대신 Gradle 표준 platform() BOM import를
// 사용한다(securance-domain build.gradle.kts 주석 참고 — 이 환경의 Kotlin 컴파일러 플러그인 충돌 회피).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:${libs.versions.spring.boot.get()}"))
    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:${libs.versions.spring.boot.get()}"))

    implementation(project(":securance-common"))
    implementation(project(":securance-protocol"))
    implementation(project(":securance-domain"))
    implementation(project(":securance-server"))
    implementation(project(":securance-scheduler"))
    implementation(project(":securance-web"))

    // RabbitMQ/Redis는 항상 클래스패스에 두고 @ConditionalOnProperty로 활성화 여부만 제어한다
    // (계획서 6절 — 재배포 없이 설정 변경만으로 on/off 전환).
    implementation("org.springframework.boot:spring-boot-starter-amqp")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")

    // 헬스체크/메트릭 엔드포인트(2026-08-13 코드 리뷰 지적) — 이전까지 운영자가 게이트 TCP
    // 연결/DB 쓰기 큐 적체 등 장애를 알 수 있는 유일한 경로가 로그 파일 육안 확인뿐이었다.
    // /actuator/health, /actuator/metrics를 노출해 최소한의 외부 모니터링 연동 지점을 만든다.
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-web")
    // 컨텍스트 로드 스모크 테스트(Opus 리뷰 지적 — securance-app에 테스트가 전무했음)용 임베디드 DB.
    // 운영 DB(MariaDB)를 대신해 H2로 전체 빈 조립을 검증한다(Hibernate ddl-auto=create-drop으로
    // 엔티티에서 스키마를 생성하고, 기동 시 DB 객체 점검은 끈다).
    testRuntimeOnly("com.h2database:h2")
    testRuntimeOnly("org.jetbrains.kotlin:kotlin-reflect:${libs.versions.kotlin.get()}")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("securance-app.jar")
}

// 개발자 PC의 접속 정보(비밀번호 포함)가 배포 산출물에 섞여 나가지 않게 한다.
// jar로 local 프로필을 쓸 때는 jar 옆 config/ 폴더나 --spring.config.additional-location으로 지정한다.
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    exclude("application-local.yml", "application-local.yaml")
}
tasks.named<Jar>("jar") {
    exclude("application-local.yml", "application-local.yaml")
}
