# FAST Havale Sistemi

Bir bankanın FAST havalesini yürüten beş mikroservis. Hangi servis ne zaman çökerse çöksün para kaybolmaz ve iki kez gitmez. Kurallar ve gerekçeler [`SPEC.md`](SPEC.md) dosyasındadır.

```mermaid
flowchart LR
    M([Müşteri]) -->|REST| T[transfer]
    T -->|gRPC| F[fraud]
    T -->|gRPC| A[account]
    T -->|gRPC| G["fast-gateway<br/>(karşı banka simülatörü)"]
    T <-->|saga| W[(Temporal)]
    T -->|outbox| D[Debezium] --> K[Kafka] --> N[notification]
```

Bir havale şu sırayla ilerler: risk kontrolü, bakiye blokesi, FAST gönderimi, paranın düşülmesi. Karşı banka kabul etmezse bloke kalkar. Karşı bankanın ne yaptığı bilinmiyorsa bloke yerinde kalır ve önce sorulur.

## Gerekenler

- Docker ve Docker Compose
- Derlemek ve test etmek için Java 25. Maven gerekmez, `./mvnw` indirir.

## Çalıştırma

```bash
docker compose up --build -d --wait
```

| Adres | Ne |
|---|---|
| `localhost:8082`-`8084` | Müşteri API'si (`transfer`, üç örnek) |
| `localhost:8182`-`8184` | Hesap sorgusu (`account`, üç örnek) |
| `localhost:8382` | Simülatör ayarı (`fast-gateway`) |
| <http://localhost:8233> | Temporal arayüzü: her havalenin adımları |
| <http://localhost:18080> | Kafka arayüzü (`admin` / `admin`) |

Kimlik doğrulama yoktur; portlar yalnızca bu makineden açıktır.

## Demo

Örnek hesap `TR060006200000000000001001`, bakiyesi 1.000,00 TL.

### 1. Başarılı havale

```bash
curl -s localhost:8082/transfers \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-1' \
  -d '{"senderIban":"TR060006200000000000001001","receiverIban":"TR540006400000000000002001","amount":"100.00"}'
```

Cevap `202` ve `PENDING`'dir; sonucu cevaptaki `transferId` ile sorun:

```bash
curl -s localhost:8082/transfers/<transferId>
curl -s localhost:8182/accounts/TR060006200000000000001001
```

Durum `COMPLETED`, bakiye `900.00` olur. İlk komutu aynı `Idempotency-Key` ile tekrarlarsanız aynı `transferId` döner, para ikinci kez düşmez.

### 2. Karşı banka cevap vermiyor

Karşı banka ödemeyi kabul eder ama cevabı kaybolur:

```bash
curl -s -X PUT localhost:8382/simulator/behaviors/TR270006400000000000002002 \
  -H 'Content-Type: application/json' -d '{"mode":"ACCEPT_NO_RESPONSE","times":1}'
curl -s localhost:8082/transfers \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-2' \
  -d '{"senderIban":"TR060006200000000000001001","receiverIban":"TR270006400000000000002002","amount":"100.00"}'
```

Havale birkaç saniye `PENDING` kalır, `transfer` karşı bankaya sorar ve tek ödemeyle `COMPLETED` olur. Diğer modlar: `REJECT`, `UNAVAILABLE`, `DROP_NO_RESPONSE`, `ACCEPT`.

### 3. Servis havale sırasında çöküyor

```bash
curl -s -X PUT localhost:8382/simulator/behaviors/TR270006400000000000002002 \
  -H 'Content-Type: application/json' -d '{"mode":"ACCEPT_NO_RESPONSE","times":1}'
curl -s localhost:8082/transfers \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-3' \
  -d '{"senderIban":"TR060006200000000000001001","receiverIban":"TR270006400000000000002002","amount":"100.00"}'
docker compose kill transfer
docker compose up -d --wait transfer
```

`transfer` açılınca havale kaldığı yerden sürer ve `COMPLETED` olur.

### 4. Bildirim servisi kapalı

```bash
docker compose stop notification
curl -s localhost:8082/transfers \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-4' \
  -d '{"senderIban":"TR060006200000000000001001","receiverIban":"TR540006400000000000002001","amount":"100.00"}'
docker compose start notification
docker compose logs -f notification
```

Havale bildirimi beklemeden tamamlanır; servis açılınca `Bildirim gönderildi` satırı düşer.

### Durdurma

```bash
docker compose down        # veri kalır
docker compose down -v     # veri de silinir
```

## Geliştirme

```bash
./mvnw clean verify                     # derleme, biçim kontrolü, bütün testler
./mvnw -pl transfer verify              # tek servis
./mvnw -pl e2e-tests -am verify         # uçtan uca testler
./mvnw spotless:apply                   # biçimlendirme
```

Testler Docker ister; gereken veritabanı, Kafka ve Temporal'ı kendileri açar.

| Klasör | İçerik |
|---|---|
| `contracts/` | REST, gRPC ve olay sözleşmeleri; koddan önce değişir |
| `transfer/`, `account/`, `fraud/`, `fast-gateway/`, `notification/` | Servisler; her birinin kendi veritabanı var |
| `e2e-tests/` | Gerçek servislerle senaryolar |
| `tasks/plan.md` | İş sırası; görevler GitHub Issues'dadır |
