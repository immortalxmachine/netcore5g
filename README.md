# NetCore5G

A simplified **5G core network-function simulator** in Java 17 / Spring Boot 3:
NRF, AMF and SMF as REST microservices, and a multithreaded UDP **UPF** with a GTP-U-style tunnel header.

> **All traffic and KPI data is simulated.** There is no real radio, UE or gNB; a load generator plays those roles.

Status: work in progress. Interfaces are defined in [docs/CONTRACTS.md](docs/CONTRACTS.md).
