# 파일 목적: 운영 서버 컨테이너 이미지(기획서 07 "인프라", Sprint 6 배포).
#
# 두 단계로 만든다.
#  1) build: JDK 로 실행 가능한 jar(bootJar)를 만든다. 테스트는 CI 가 이미 돌리므로 여기서는 건너뛴다.
#  2) run: JRE 만 있는 가벼운 이미지에 jar 하나만 담는다. 소스·Gradle 캐시는 들어가지 않는다.
# Oracle 무료 VM(ARM)과 PC(x86) 모두에서 같은 Dockerfile 로 빌드된다(temurin 이미지가 두 아키텍처를 모두 제공).

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY config ./config
COPY src ./src
RUN chmod +x gradlew && ./gradlew bootJar --no-daemon -x test

FROM eclipse-temurin:21-jre
WORKDIR /app
# root 가 아닌 사용자로 실행한다(컨테이너가 뚫려도 피해를 줄인다).
RUN useradd --system --uid 10001 praylist
COPY --from=build /src/build/libs/*.jar /app/app.jar
# local 저장소 모드(R2 미설정)일 때 업로드 파일이 놓이는 곳. docker-compose.prod.yml 이 볼륨을 붙인다.
RUN mkdir -p /app/data/media && chown -R praylist /app/data
USER praylist
EXPOSE 8080
# 무료 VM 메모리(진도카드와 공유)를 고려해 힙 상한을 컨테이너 메모리의 70% 로 둔다.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "/app/app.jar", "--spring.profiles.active=prod"]
