# syntax=docker/dockerfile:1.7
FROM eclipse-temurin:21-jre-alpine

RUN apk add --no-cache curl tzdata \
    && cp /usr/share/zoneinfo/Asia/Shanghai /etc/localtime \
    && echo "Asia/Shanghai" > /etc/timezone

WORKDIR /app

ARG MODULE_JAR
COPY ${MODULE_JAR} /app/app.jar

ENV JAVA_OPTS="-Xms64m -Xmx192m -XX:MaxMetaspaceSize=128m"

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
