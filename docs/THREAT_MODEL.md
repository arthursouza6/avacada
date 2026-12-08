# Modelo de Ameaça e Segurança — Fragmented Learning (Qualidade de Pavimento)

**Disciplina:** GAT108 — Automação Avançada (2026/2) — Capacidade 9  
**Autor:** Arthur Amaral Públio de Souza (`arthur.souza6@estudante.ufla.br`)  
**Escopo:** Nó ciberfísico embarcado (Samsung Galaxy Tab S9) + cooperação local em frota multi-nó via Wi-Fi.

---

## 1. Ativos Protegidos
1. **Trajetória e Localização Precisa (PII — LGPD):** Latitude, longitude, pontos de parada recorrentes e rotina de deslocamento do condutor/operador.
2. **Anotações e Contexto Semântico:** Notas descritivas de eventos (`note`), histórico de marcações manuais (Waze) e identificação do motor decisório aplicado ao registro.
3. **Chave Criptográfica Mestra:** Chave simétrica AES-256-GCM armazenada exclusivamente no `AndroidKeyStore`.

---

## 2. Superfície de Ataque e Adversários Considerados
| Ameaça / Adversário | Vetor de Ataque | Mitigação Implementada | Risco Residual Declarado |
| :--- | :--- | :--- | :--- |
| **A1 — Extração física do armazenamento local / backup ADB** | Acesso ao arquivo SQLite (`pavement_events_encrypted.db`) ou backup automático Android | `android:allowBackup="false"`; campos sensíveis (`lat`, `lon`, `note`, `engine`) cifrados individualmente por `AesGcmVault` (AES-256-GCM) | Metadados operacionais não identificáveis (timestamp, severidade, $\chi^2$) permanecem em claro para indexação rápida |
| **A2 — Reutilização de IV / Ataque de texto cifrado repetido** | Correlação de dois buracos gravados na mesma coordenada pelo mesmo bloco cifrado | `SecureRandom` / Keystore `setRandomizedEncryptionRequired(true)` gera **IV único de 12 bytes** por operação de cifragem (`IV1 != IV2`) | Nenhum para volume de eventos em escala veicular (< $2^{32}$ registros por chave) |
| **A3 — Adulteração silenciosa de banco local** | Modificação de bytes no SQLite para forjar ou apagar coordenadas de um evento | Tag de autenticação GCM de **128 bits** verificada em `decrypt()`, lançando `AEADBadTagException` na menor violação | Exclusão completa da linha inteira no SQLite ainda é detectável apenas pela contagem de IDs |
| **A4 — Extração de chave em RAM ou código-fonte** | Engenharia reversa do APK ou leitura de `SharedPreferences` | Chave AES-256 gerada e mantida dentro do enclave de hardware TEE via `AndroidKeyStore` (`pavement_quality_aes256_gcm_v1`), nunca versionada no Git | Em ambientes JVM de teste sem hardware TEE, `KeystoreKeyProvider` usa chave efêmera em RAM (nunca persistida em disco) |
| **A5 — Vazamento de localização para nuvem / terceiros** | Telemetria enviada a APIs externas ou servidores de inferência | Arquitetura 100% offline; zero chamadas HTTP/HTTPS externas; degrau de nuvem removido (Figura 14) | Comunicação UDP ocorre apenas em sub-rede local controlada (ponto de acesso da frota) |
| **A6 — Interceptação ou spoofing em rede local Wi-Fi (Frota)** | Captura ou injeção de pacotes UDP (`OBS` / `SYNC_RESP`) na rede ad-hoc | Operação restrita a ponto de acesso dedicado da equipe; validação de invariantes geográficas e limites físicos no `FleetCoordinator` | **Limitação declarada:** pacotes UDP intra-frota trafegam em claro na LAN sem autenticação HMAC/DTLS entre pares (próximo passo para TRL 7) |

---

## 3. O que Fica em Claro vs. O que é Cifrado no SQLite (`EncryptedEventStore`)

| Coluna no SQLite | Formato em Repouso | Justificativa de Engenharia e Privacidade |
| :--- | :---: | :--- |
| `id`, `timestamp_ms`, `node_id` | **Em Claro** | Permitem ordenação temporal, contagem e auditoria de origem na frota sem expor onde o veículo esteve |
| `severity`, `chi2`, `peak_az`, `speed_mps`, `fused_nodes` | **Em Claro** | Indicadores físicos agregados de desempenho mecânico sem vínculo geográfico ou pessoal (PII) |
| `enc_sensitive_blob` (`lat`, `lon`, `note`, `engine`) | **Cifrado (AES-256-GCM + IV 12B único)** | Coordenadas geográficas permitem inferir endereço residencial, rotina e identidade do condutor (LGPD); cifradas por registro com tag de autenticidade |

---

## 4. Conformidade com Privacidade (Requisito Não Funcional 2.4)
- **Zero envio para internet/nuvem:** Todo o processamento (MQP, aprendizado $O(1)$, MLP local, validação JSON e cofre AES-GCM) roda localmente no Samsung Galaxy Tab S9.
- **Soberania sobre dados brutos:** Os logs CSV gravados pelo operador em `Downloads` destinam-se exclusivamente a ensaios laboratoriais controlados sob custódia direta do pesquisador.
