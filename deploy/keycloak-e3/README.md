# deploy/keycloak-e3 — plan 2672 WI4 Phase 4（E-3）本地 Keycloak

Keycloak 26.0 作为 nop 网关 `KeycloakJwtTokenResolver` 的 JWT issuer 实测对象。
声明式：realm `e3` + client + test user 全部由 `realm-e3.json` import（`--import-realm`）。

## 最小复现命令

```bash
cd deploy/keycloak-e3
docker compose up -d                       # 首次会拉镜像 quay.io/keycloak/keycloak:26.0
# 就绪探测（约 20-40s）：
curl -sf http://127.0.0.1:8090/realms/e3/.well-known/openid-configuration >/dev/null && echo KC_READY
```

宿主端口 **8090**（共享主机 8080 已被占用）；容器内 8080。issuer 固定为
`http://127.0.0.1:8090/realms/e3`（`KC_HOSTNAME` 钉住，token `iss` 稳定）。

## 声明面（realm-e3.json）

| 项 | 值 |
|---|---|
| realm | `e3`，accessTokenLifespan=60s（供过期 token 用例，不必等 5 分钟） |
| client `nop-gateway` | public client，`directAccessGrantsEnabled=true`（password flow）；audience mapper → `aud=nop-gateway` |
| client `nop-service` | confidential，secret `nop-service-secret`，`serviceAccountsEnabled=true`（client_credentials）；audience mapper → `aud=nop-gateway` |
| user | `alice` / `alice-pass`，realm role `ai-user`（→ `preferred_username`、`realm_access.roles`） |

## 取 token（实测命令样例）

```bash
# password flow
curl -s http://127.0.0.1:8090/realms/e3/protocol/openid-connect/token \
  -d grant_type=password -d client_id=nop-gateway \
  -d username=alice -d password=alice-pass -d scope=openid | jq -r .access_token

# client_credentials
curl -s http://127.0.0.1:8090/realms/e3/protocol/openid-connect/token \
  -d grant_type=client_credentials -d client_id=nop-service \
  -d client_secret=nop-service-secret | jq -r .access_token
```

## 清理

```bash
docker compose down        # 不带 -v：无命名卷，容器即全部状态
```
