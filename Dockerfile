FROM eclipse-temurin:17-jdk-alpine AS build
WORKDIR /app
COPY backend/src ./backend/src
RUN mkdir -p out && javac -encoding UTF-8 -d out backend/src/com/worldpick/*.java

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
COPY --from=build /app/out ./out
COPY frontend ./frontend
EXPOSE 3000
CMD ["java", "-cp", "out", "com.worldpick.Server"]
