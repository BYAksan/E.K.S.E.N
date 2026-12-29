# Homelab API

Tablet (E.K.S.E.N Kiosk) için FastAPI tabanlı homelab servisidir. JSON
uçları: `GET /api/state`, allowlist aksiyonlar ve
To-Do uçları.

## Güvenlik modeli

- Tüm `/api/*` uçları **`X-API-Key`** HTTP başlığını zorunlu kılar
  (`secrets.compare_digest` ile zamanlama saldırısına karşı güvenli karşılaştırma).
  Eksik/hatalı anahtar → `401 {"detail": "Invalid or missing API key"}`.
- `GET /health` kimlik doğrulaması gerektirmez (Docker healthcheck için).
- Sunucu tabletten **asla serbest shell komutu almaz**. `POST /api/actions/{action_id}`
  yalnızca sunucu tarafındaki `ALLOWED_ACTIONS` sözlüğünde tanımlı kimlikleri
  çalıştırır; tanımlı olmayan her `action_id` → `404`.
- `HOMELAB_API_KEY` ayarlanmamışsa sunucu başlarken uyarı verir ve tüm `/api/*`
  istekleri `503` döner (hiçbir veri sızmaz, hiçbir erişim verilmez).

## Hızlı başlangıç — Docker Compose (önerilen)

```bash
cd homelab-api
cp .env.example .env
# .env içindeki HOMELAB_API_KEY'i güçlü rastgele bir değerle değiştirin:
python -c "import secrets; print(secrets.token_hex(32))"

docker compose up -d --build
# Loglar: docker compose logs -f
# Sağlık kontrolü: curl http://localhost:8080/health
```

Servis `8080` portunda dinler (`HOMELAB_PORT` ile değiştirilebilir). To-Do'lar
`./data/todos.json` içinde saklanır; Docker soketi salt okunur (`ro`) olarak
mount edilir ve servis durumları için kullanılır.

## Yerel geliştirme — Python venv

```bash
cd homelab-api
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt

cp .env.example .env   # HOMELAB_API_KEY'i düzenleyin
# Yerelde TODOS_FILE varsayılanı: ./data/todos.json

uvicorn app.main:app --host 0.0.0.0 --port 8080 --reload
```

Tarayıcıda OpenAPI dokümantasyonu: `http://localhost:8080/docs`

## Ortam değişkenleri

| Değişken | Varsayılan | Açıklama |
|---|---|---|
| `HOMELAB_API_KEY` | — (zorunlu) | `X-API-Key` başlığı ile karşılaştırılan gizli anahtar |
| `HOMELAB_PORT` | `8080` | Sunucu portu (compose port yayını) |
| `TODOS_FILE` | `data/todos.json` (Docker'da `/data/todos.json`) | To-Do JSON deposu |
| `MONITORED_SERVICES` | `adguard,jellyfin,nginx` | Virgülle ayrılmış izlenen servisler |
| `ENABLE_DOCKER_ACTIONS` | `false` | `true` olmadan docker aksiyonları (örn. `restart_jellyfin`) çalışmaz |
| `DOCKER_TIMEOUT_SECONDS` | `10` | Docker CLI çağrıları için zaman aşımı |

## Tablet bağlantısı (E.K.S.E.N Ayarları)

1. Homelab PC'nin yerel IP'sini öğrenin (örn. `192.168.1.50`).
2. Tablette **E.K.S.E.N → Ayarlar → Homelab API** bölümüne:
   - **API URL**: `http://192.168.1.50:8080`
   - **API Key**: `.env` içindeki `HOMELAB_API_KEY` değeriyle aynı
3. Kaydedin; tablet bir sonraki polling'de `GET /api/state` ile bağlanır.

Örnek elle istek:

```bash
curl -H "X-API-Key: $HOMELAB_API_KEY" http://localhost:8080/api/state
curl -X POST -H "X-API-Key: $HOMELAB_API_KEY" http://localhost:8080/api/actions/disk_summary
curl -X POST -H "X-API-Key: $HOMELAB_API_KEY" -H "Content-Type: application/json" \
     -d '{"title": "Sunucu disk temizliği"}' http://localhost:8080/api/todos
```

## Endpoint'ler

| Metot | Yol | Açıklama |
|---|---|---|
| GET | `/health` | Kimlik doğrulamasız sağlık kontrolü → `{"status": "ok"}` |
| GET | `/api/state` | Host metrikleri + servisler + aksiyonlar + todolar (Bölüm 6 şeması) |
| POST | `/api/actions/{action_id}` | Allowlist aksiyonu çalıştırır → `{"ok": bool, "message": str}` |
| POST | `/api/todos` | Yeni todo (`{"title": "..."}`) → `201 {"id", "title", "done"}` |
| POST | `/api/todos/{id}/toggle` | `done` durumunu tersine çevirir |
| DELETE | `/api/todos/{id}` | Todo siler → `{"ok": true}` |

## Yeni allowlist aksiyonu ekleme

Aksiyonlar yalnızca `app/actions.py` içindeki `ALLOWED_ACTIONS` sözlüğüne
eklenerek tanımlanır; tabletten gelen kimlik asla komut satırına dönmez:

```python
def _uptime_summary() -> ActionResult:
    import psutil, time
    hours = int((time.time() - psutil.boot_time()) / 3600)
    return ActionResult(ok=True, message=f"Sistem {hours} saattir açık.")

ALLOWED_ACTIONS["uptime_summary"] = ActionDef(
    id="uptime_summary",
    label="Çalışma Süresi",
    category="info",
    confirm_required=False,
    handler=_uptime_summary,
)
```

Dinamik buton tablet arayüzünde `GET /api/state` içindeki `actions` listesinde
otomatik görünür. Tehlikeli bir işlem ekleyecekseniz `confirm_required=True`
yapın ve gerekirse `ENABLE_DOCKER_ACTIONS` benzeri bir bayrakla koruma ekleyin.

## Testleri çalıştırma

```bash
cd homelab-api
python -m venv /tmp/homelab-test-venv
source /tmp/homelab-test-venv/bin/activate
pip install -r requirements.txt
python -m pytest -v
```

Tüm testler `TestClient` ile çalışır; To-Do deposu her testte `tmp_path`
içinde izole edilir.
