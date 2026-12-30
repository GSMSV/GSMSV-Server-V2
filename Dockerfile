# 빌드: JDK에서 bootJar만 만든다 (테스트는 CI에서 돈다)
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

# 의존성 내려받기를 따로 캐시한다. 소스가 바뀌어도 이 층은 다시 만들지 않는다
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
RUN chmod +x gradlew && ./gradlew --no-daemon dependencies > /dev/null

COPY src ./src
RUN ./gradlew --no-daemon bootJar -x test \
    && cp "$(ls build/libs/*.jar | grep -v -- '-plain.jar' | head -n 1)" /workspace/app.jar

# 실행: JRE만 담아 이미지 크기를 줄인다. 비밀값은 이미지에 넣지 않고 실행할 때 환경 변수로 받는다
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home gsmsv
WORKDIR /app
COPY --from=build --chown=gsmsv:gsmsv /workspace/app.jar app.jar
# 서버의 배포 스크립트가 검증한 이미지에서 compose 파일을 꺼내 쓴다 (deploy/pull-deploy.sh)
COPY deploy/compose.yml deploy/compose.yml
# 파일 저장 volume의 마운트 지점. 빈 named volume은 처음 붙을 때 이 디렉터리의 소유자를 물려받아 gsmsv가 쓸 수 있다
RUN mkdir /app/data && chown gsmsv:gsmsv /app/data
USER gsmsv
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
