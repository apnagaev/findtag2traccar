FROM eclipse-temurin:21-jdk AS compile
WORKDIR /work
COPY lib/ lib/
COPY src/ src/
COPY build.sh checksums.txt ./
RUN sh build.sh

FROM gcr.io/distroless/java21-debian13@sha256:6346651abcb5366c643d3fa9cb7cf9b1239df4fa908c0c9244fb6bd7fead96f1
WORKDIR /app
COPY --from=compile /work/lib/ /app/lib/
COPY --from=compile /work/bridge.jar /app/bridge.jar
COPY licenses/ /app/licenses/
USER 65532:65532
ENTRYPOINT ["/usr/bin/java","-Xms16m","-Xmx96m","-XX:+ExitOnOutOfMemoryError","-XX:-UsePerfData","-Djava.io.tmpdir=/tmp","-Duser.timezone=UTC","-cp","/app/bridge.jar:/app/lib/*","biz.nagaev.tagbridge.Service"]
CMD ["run"]
