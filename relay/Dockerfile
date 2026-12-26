FROM golang:1.24-alpine AS build
WORKDIR /src
COPY server/go.mod server/*.go ./
RUN CGO_ENABLED=0 go test ./... && CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /wristgit-relay .
FROM scratch
COPY --from=build /wristgit-relay /wristgit-relay
USER 65532:65532
EXPOSE 8443
ENTRYPOINT ["/wristgit-relay"]
