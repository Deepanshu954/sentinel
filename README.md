# Sentinel

[![CI](https://github.com/Deepanshu954/sentinel/actions/workflows/ci.yml/badge.svg)](https://github.com/Deepanshu954/sentinel/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**Autoscaling that acts before the load arrives.** Sentinel watches API traffic, predicts the request rate a few minutes
ahead, and adds or removes replicas only when the prediction is trustworthy.

Three services in three languages: a Go gateway, a Java orchestrator and a Python ML service, connected by Kafka.

```mermaid
flowchart LR
    Client -->|request + JWT| Gateway["Gateway<br/>Go"]
    Gateway -->|proxy| Backend["Demo backend<br/>1 to 6 replicas"]
    Gateway -->|api.events| Kafka[(Kafka)]
    Gateway -.->|rate limit| Redis[(Redis)]
    Kafka --> Orchestrator["Orchestrator<br/>Java, Spring Boot"]
    Orchestrator -->|26 features| Influx[(InfluxDB)]
    Orchestrator -->|"/predict"| ML["ML service<br/>Python, XGBoost"]
    Orchestrator -->|audit log| Postgres[(PostgreSQL)]
    Orchestrator -->|scale| Sidecar["Scaling sidecar"] --> Backend
```

## How a scaling decision is made

1. **Observe.** The gateway checks the JWT, applies a per-client rate limit, forwards the request and publishes an event to Kafka.
2. **Summarise.** A Kafka Streams job turns the events into 26 features: time of day, request rates over 1 to 30 minutes, latency spread, trends.
3. **Predict.** Every 5 seconds, three XGBoost models predict the coming request rate: a central value, a low and a high one.
4. **Judge.** The closer the low and high values are, the higher the confidence. Below 0.75, nothing happens.
5. **Act.** The scaling policy picks the replica count. A cooldown, a delay before scaling in and a step limit stop it from flapping.
6. **Record.** Every decision goes to PostgreSQL, and Prometheus and Grafana show it live.

An Isolation Forest behind `/anomaly` also tells unusual traffic from normal traffic.

## Run it

You need Docker with Compose, Python 3.11 or newer, and about 3 GB of free memory.

```bash
git clone https://github.com/Deepanshu954/sentinel.git
cd sentinel
cp .env.example .env
bash launch.sh
```

Then watch it scale. The demo sends normal traffic, a surge and a recovery, and changes real container replicas:

```bash
bash scripts/demo.sh
```

| What | Where |
|---|---|
| Gateway | http://localhost:8080 |
| Orchestrator status and last actions | http://localhost:8090/api/status, http://localhost:8090/api/actions |
| ML service (interactive API docs) | http://localhost:8000/docs |
| Grafana (`admin` / `sentinel`) | http://localhost:3000 |
| Prometheus | http://localhost:9090 |

`./sentinel.sh` and `make help` list the other commands. The passwords in this repository are for local use only.

## Tests

```bash
cd gateway && go test ./...
cd orchestrator && mvn test
cd ml-service && pip install -r requirements.txt pytest && python -m pytest
```

They run on every pull request. With the stack running, `bash scripts/validate_sentinel.sh` also checks the services end to end.

## Design choices

- **Go for the gateway.** It sits in the path of every request, so it has to be light and handle many connections.
- **Kafka between gateway and orchestrator.** Analysis can be slow or down without slowing requests.
- **Prediction range instead of a single number.** The gap between the low and high prediction is a cheap measure of doubt.
- **If Redis is down, requests pass.** Losing the rate limit for a while is better than losing the API.
- **The executor is an interface.** Local Docker scaling works today. The AWS class marks where cloud scaling would go.

## Limits

- It scales Docker containers on one machine. AWS scaling is a stub.
- The committed models are trained on generated or public traffic data, not on production traffic.
- CPU use, connections, cache hit ratio, replica count and queue depth are placeholders in the live features.
- The [research paper](docs/research-paper.pdf) behind the project describes an LSTM and XGBoost ensemble. Only XGBoost is
  built, and the paper's figures have not been reproduced with this code.

## Find your way

| Folder | Contents |
|---|---|
| [`gateway/`](gateway) | Go: JWT, rate limit, proxy, Kafka producer ([docs](docs/service_gateway.md)) |
| [`orchestrator/`](orchestrator) | Java: features, confidence gate, scaling policy ([docs](docs/service_orchestrator.md)) |
| [`ml-service/`](ml-service) | Python: API, training, dataset adapters ([docs](docs/service_ml.md), [datasets](docs/DATASET_PREP_GUIDE.md)) |
| [`demo-backend/`](demo-backend), [`scaling-sidecar/`](scaling-sidecar) | The service that gets scaled, and the helper that scales it |
| [`infra/`](infra) | Prometheus and Grafana setup ([docs](docs/infrastructure.md)) |

## License

[MIT](LICENSE)
