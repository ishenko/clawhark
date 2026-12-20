FROM golang:1.26-alpine AS build
WORKDIR /src
COPY go.mod main.go private.go ./
RUN mkdir -p /volume/audio && chown -R 10001:10001 /volume && chmod 700 /volume /volume/audio && CGO_ENABLED=0 go build -trimpath -o /receive .
FROM scratch
COPY --from=build /receive /receive
COPY --from=build --chown=10001:10001 /volume /data
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["/receive"]
