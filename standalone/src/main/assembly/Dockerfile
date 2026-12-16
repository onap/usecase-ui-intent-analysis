FROM nexus3.onap.org:10001/eclipse-temurin:17.0.21.1_2-jre-noble

WORKDIR /app
ADD usecase-ui-intent-analysis-*-linux64.tar.gz ./
RUN install -d -o 65534 -g 65534 logs

USER 65534:65534
EXPOSE 8083
CMD ["java", "-jar", "/app/usecase-ui-intent-analysis.jar"]
