# Spec: FAST Havale Sistemi — V1

Durum: **onaylandı** (2026-12-22)

## 1. Amaç

Banka müşterisi gönderen IBAN, alıcı IBAN ve tutar vererek başka bir bankaya FAST havalesi yapar. Havale beş adımdan ve dört uzak servisten geçer; adımların arasında ortak bir veritabanı transaction'ı yoktur. Sistem bu yüzden orchestration tabanlı bir saga ile çalışır.

Başarının ölçüsü, hangi servis ne zaman çökerse çöksün şu dört kuralın bozulmamasıdır:

- **K1.** Karşı banka ödemeyi kabul ettiyse para gönderenin hesabından tam bir kez düşer.
- **K2.** Karşı banka ödemeyi kabul etmediyse para düşmez ve bloke kalkar.
- **K3.** Karşı bankanın ne yaptığı bilinmiyorsa bloke yerinde kalır. Tahminle ne düşülür ne serbest bırakılır.
- **K4.** Bir havale için karşı bankada en fazla bir ödeme oluşur.

### Servisler

| Modül | Port | Sorumluluk | Çağırdığı servisler |
|---|---|---|---|
| `account` | 8182 | Hesap bakiyesi, bloke, capture, release | yok |
| `fraud` | 8282 | Tutar limiti ve kara liste kontrolü | yok |
| `fast-gateway` | 8382 | Karşı banka simülatörü | yok |
| `notification` | 8482 | Müşteri bildirimi (V1'de veritabanına kaydeder ve loglar) | yok |
| `transfer` | 8082 | Müşteri API'si, saga orchestrator | diğer dördü |

Katılımcılar birbirini tanımaz; yalnızca `transfer` onları çağırır. Yapım sırası: sözleşmeler → dört katılımcı (paralel yapılabilir) → `transfer` → uçtan uca testler.

### Terimler

- **Bloke (hold):** Tutar hesapta durur ama kullanılamaz.
- **Capture:** Bloke kesinleşir, para hesaptan düşer.
- **Release:** Bloke kalkar, para yeniden kullanılabilir olur.
- **Pivot:** Geri dönülmez nokta. Öncesinde hata olursa geri sarılır, sonrasında işlem mutlaka ileri tamamlanır.
- **Sonucu belirsiz deneme:** İsteğin karşı tarafta işlenip işlenmediğini bilmediğimiz çağrı.

## 2. Varsayımlar

İstekte yazmayan, benim seçtiğim kararlar. Yanlış olanı onaydan önce düzeltin.

1. `POST /transfers` sonucu beklemez: havaleyi kaydeder ve `202` döner. Müşteri sonucu `GET /transfers/{id}` ile öğrenir. Karşı banka hiç cevap vermeyebileceği için HTTP isteği açık tutulmaz.
2. Bildirim hem başarılı hem başarısız sonuçta gönderilir (bkz. 17).
3. Para birimi yalnızca TRY'dir. Tutar sıfırdan büyüktür, en fazla iki ondalık taşır. Ücret ve komisyon yoktur.
4. Tam 50.000,00 TL geçer, 50.000,01 TL reddedilir.
5. IBAN `TR` ile başlayan 26 karakterdir ve mod-97 kontrolünden geçer. Gönderen ve alıcı farklı olmalıdır. Alıcının gerçekten başka bankada olduğu V1'de kontrol edilmez.
6. Fraud servisine ulaşılamazsa havale yapılmaz.
7. Blokenin süresi kendiliğinden dolmaz. Dolsaydı karşı bankanın kabul ettiği bir ödemenin parası serbest kalabilirdi.
8. Hesaplar ve kara liste Flyway ile yüklenen örnek veriden gelir; bunları yöneten API yoktur.
9. Veri erişimi JPA yerine `JdbcClient` ile yapılır. Saga'nın dayandığı kilit ve koşullu `UPDATE` sorguları kodda açıkça görünür.

## 3. Saga

### 3.1 Adımlar ve telafiler

| # | Adım | Tür | Telafisi | Neden |
|---|---|---|---|---|
| 1 | Fraud kontrolü | Telafi gerektirmez | **Yok** | Yalnızca karar üretir; para ya da bakiye değişmez, geri alınacak bir etki yoktur. |
| 2 | Bakiye blokesi | Telafi edilebilir | **Release** | Müşterinin parasını kullanılamaz hale getirir; havale olmayacaksa kaldırılmalıdır. |
| 3 | FAST gönderimi | **Pivot** | **Yok** | Karşı bankanın kabul ettiği ödeme geri alınamaz. Reddettiği ödemede ise geri alınacak bir şey yoktur. |
| 4 | Capture | Tekrar denenebilir | **Yok** | Pivottan sonradır. Para karşı bankaya gitmiştir, tek doğru yön tamamlamaktır. |
| 5 | Bildirim | Tekrar denenebilir | **Yok** | Gönderilmiş bildirim geri alınamaz. Bildirimin başarısızlığı para hareketini etkilemez. |

**Telafi sırası:** Telafiler adımların ters sırasıyla çalışır. V1'de telafisi olan tek adım bloke olduğundan zincir tek halkadır: `release`. Sonra müşteriye başarısızlık bildirimi gider. Pivottan önce yeni bir telafi edilebilir adım eklenirse onun telafisi `release`'ten önce çalışır.

**Release ne zaman çağrılır?**

- Bloke başarılı olduysa ve FAST kesin olarak olmadıysa.
- Bloke çağrısının denemeleri tükendiyse ya da beklenmeyen bir 4xx geldiyse. Bu durumda blokenin konup konmadığı bilinmeyebilir; release her iki durumda da güvenlidir (bkz. 5.3).

Fraud reddinde ve bloke reddinde (ör. yetersiz bakiye) release çağrılmaz, çünkü bloke yoktur.

### 3.2 Pivot

Pivot, **karşı bankanın ödemeyi kabul ettiği andır**. Orchestrator bu anı göremeyebilir: kabul gerçekleşmiş ama cevap kaybolmuş olabilir. Bu yüzden kural şudur:

> Sonucu belirsiz tek bir FAST denemesi bile varsa, karşı bankadan kesin `ACCEPTED` ya da `REJECTED` cevabı gelene kadar pivot geçilmiş gibi davranılır ve release yapılmaz.

Pivottan sonra bir adım başarısız olursa geri dönülmez:

- **Capture başarısızsa** başarılı olana kadar tekrar denenir. Bloke durduğu için müşteri bu arada parayı harcayamaz.
- **Bildirim başarısızsa** 10 denemeden sonra bırakılır. Havale `COMPLETED` kalır, `notificationStatus` `FAILED` olur.

### 3.3 Durum makinesi

```mermaid
stateDiagram-v2
    [*] --> FRAUD_CHECK
    FRAUD_CHECK --> HOLD: onay
    FRAUD_CHECK --> NOTIFY: ret / denemeler tükendi
    HOLD --> FAST_SEND: bloke kondu
    HOLD --> NOTIFY: ret (yetersiz bakiye vb.)
    HOLD --> RELEASE: denemeler tükendi / beklenmeyen 4xx
    FAST_SEND --> CAPTURE: ACCEPTED (pivot)
    FAST_SEND --> RELEASE: REJECTED / hiçbir deneme işlenmedi
    FAST_SEND --> FAST_SEND: sonuç belirsiz, sorgula
    CAPTURE --> NOTIFY: para düştü
    RELEASE --> NOTIFY: bloke kalktı
    NOTIFY --> DONE: gönderildi / vazgeçildi
    HOLD --> MANUAL_REVIEW: beklenmeyen 409
    FAST_SEND --> MANUAL_REVIEW: beklenmeyen 4xx
    CAPTURE --> MANUAL_REVIEW: 4xx
    RELEASE --> MANUAL_REVIEW: 4xx
    DONE --> [*]
```

Müşterinin gördüğü `status`, iç adımdan ayrıdır:

| `status` | Anlamı | Ne zaman |
|---|---|---|
| `PENDING` | Sürüyor | Sonuç kesinleşene kadar (`RELEASE` ve `MANUAL_REVIEW` dahil) |
| `COMPLETED` | Para gitti | Capture biter bitmez; bildirim beklenmez |
| `REJECTED` | İş kuralı reddi, para düşmedi | Fraud, bakiye ya da karşı banka reddi; bloke varsa kalktıktan sonra |
| `FAILED` | Teknik nedenle yapılamadı, para düşmedi | Denemeler tükendi; bloke varsa kalktıktan sonra |

`REJECTED` ve `FAILED` bir `failureCode` taşır: `FRAUD_LIMIT_EXCEEDED`, `FRAUD_BLACKLISTED`, `FRAUD_UNAVAILABLE`, `INSUFFICIENT_FUNDS`, `ACCOUNT_NOT_FOUND`, `ACCOUNT_UNAVAILABLE`, `RECEIVER_ACCOUNT_CLOSED`, `FAST_REJECTED` (karşı bankanın diğer retleri), `FAST_UNAVAILABLE`, `INTERNAL_ERROR`.

## 4. Hata yönetimi

### 4.1 Cevapların sınıflandırılması

Her çağrının sonucu dört sınıftan birine girer:

| Sınıf | Ne geldi | Karşı tarafta iş yapıldı mı? |
|---|---|---|
| `SUCCESS` | 2xx | Evet |
| `REJECTED` | 4xx | Hayır, kesin |
| `NOT_PROCESSED` | Bağlantı reddi, bağlantı kurma timeout'u, sözleşmedeki `TEMPORARILY_UNAVAILABLE` kodunu taşıyan `503` | Hayır, kesin |
| `UNKNOWN` | Cevap timeout'u, istek giderken kopan bağlantı, diğer tüm 5xx'ler, bu kodu taşımayan `503`, `408`, okunamayan cevap | **Bilinmiyor** |

Sözleşme gereği bir servis `TEMPORARILY_UNAVAILABLE` kodlu `503`'ü ancak isteği hiç işlemediyse döner. Araya giren bir proxy'nin ürettiği `503` bu kodu taşımaz ve `UNKNOWN` sayılır.

İki istisna vardır: FAST sorgusunda (`GET`) gelen `404` ret değildir (bkz. 4.3); `409` ise iş reddi değil, tutarsızlık işaretidir (bkz. 4.2).

### 4.2 Adım başına davranış

| Adım | `REJECTED` (iş reddi) | `NOT_PROCESSED` (geçici hata) | `UNKNOWN` (timeout) | Denemeler tükenince |
|---|---|---|---|---|
| Fraud | Tekrar yok → `REJECTED` | Tekrar dene | Tekrar dene; aynı karar döner | `FAILED`, telafi yok |
| Bloke | Tekrar yok → `REJECTED` | Tekrar dene | Tekrar dene; ikinci bloke oluşmaz | Release → `FAILED` |
| FAST | Tekrar yok → release → `REJECTED` | Tekrar dene | Önce sorgula (4.3) | Hiç `UNKNOWN` yoksa release → `FAILED`; varsa vazgeçilmez |
| Capture | `MANUAL_REVIEW` | Tekrar dene | Tekrar dene; para ikinci kez düşmez | Vazgeçilmez |
| Release | `MANUAL_REVIEW` | Tekrar dene | Tekrar dene; ikinci çağrı etkisizdir | Vazgeçilmez |
| Bildirim | Bırakılır, `notificationStatus=FAILED` | Tekrar dene | Tekrar dene; ikinci bildirim oluşmaz | Bırakılır, `notificationStatus=FAILED` |

Beklenmeyen 4xx'ler (sözleşmede olmayan kod, `400` vb.) bizim hatamızı gösterir ve tekrar denenmez:

- Fraud adımında havale `INTERNAL_ERROR` ile `FAILED` olur.
- Bloke adımında önce release yapılır, sonra `INTERNAL_ERROR` ile `FAILED` olur; önceki belirsiz bir deneme bloke koymuş olabilir. Yalnızca `409` `MANUAL_REVIEW`'a gider.
- FAST adımında `MANUAL_REVIEW`'a gider. Yalnızca sözleşmede tanımlı ret kodlu `422` gerçek ret sayılır ve release'e izin verir.

### 4.3 FAST'te timeout: önce sor, sonra gerekirse yeniden gönder

Son denemenin sonucu belirsizse sıradaki deneme şöyle işler:

1. `GET /payments/{transferId}` ile karşı bankaya sorulur.
2. `ACCEPTED` → capture'a geçilir.
3. `REJECTED` → release'e geçilir.
4. `404` → ödeme karşı tarafta **şu an** görünmüyor. İlk istek hâlâ yolda olabileceği için bu, release için yeterli kanıt **değildir**. Ödeme aynı `transferId` ile yeniden gönderilir. İlk istek sonradan ulaşsa bile aynı kimlik ikinci ödeme yaratmaz.
5. Sorgu da cevapsızsa durum belirsiz kalır ve bekleme süresi sonunda 1. maddeye dönülür.

Bir kez `UNKNOWN` olan havale, sonraki denemeler `NOT_PROCESSED` olsa bile belirsiz kalır. Yalnızca `ACCEPTED` ya da `REJECTED` bu durumu bitirir.

Bunun bilinen bir bedeli var: karşı banka bir timeout'tan sonra saatlerce kapalı kalırsa müşterinin parası da o kadar bloke kalır ve ödeme geç gidebilir. Alternatifi, gitmiş olabilecek bir paranın blokesini kaldırmaktır; bu K1'i bozar.

### 4.4 Tekrar deneme sayıları ve aralıkları

| Adım | Bağlantı / cevap timeout'u | Bekleme | En fazla deneme |
|---|---|---|---|
| Fraud, bloke | 1 sn / 2 sn | 1, 2, 4 sn | 4 |
| FAST, tüm denemeler `NOT_PROCESSED` | 1 sn / 5 sn | 2, 4, 8, 16 sn | 5 |
| FAST, en az bir `UNKNOWN` | 1 sn / 5 sn | 2 sn'den başlar, ikiye katlanır, en çok 5 dk | Sınırsız |
| Capture, release | 1 sn / 2 sn | 2 sn'den başlar, ikiye katlanır, en çok 5 dk | Sınırsız |
| Bildirim | 1 sn / 2 sn | 1 sn'den başlar, ikiye katlanır, en çok 5 dk | 10 |

- Deneme sayısına ilk çağrı dahildir. Sayaç her adımda sıfırdan başlar. FAST'te sorgu ve ardından gelen yeniden gönderim tek deneme sayılır.
- Her beklemeye ±%20 rastgelelik eklenir; aynı anda düşen havaleler aynı anda geri gelmez.
- Beklemeler thread uyutarak değil, veritabanındaki `next_attempt_at` ile yapılır. Çökme bekleme süresini ve sayacı sıfırlamaz.
- HTTP istemcisinin kendi otomatik tekrarı kapalıdır. Her deneme saga kaydında görünür.
- Tüm değerler `application.yml`'dedir; testler milisaniyelere indirir.

### 4.5 Telafi ya da capture da başarısız olursa

- **Geçici hata ya da timeout:** Sınırsız denenir. 10. başarısız denemede (yaklaşık 14 dakika) `attentionRequired=true` olur ve bir kez `ERROR` loglanır. Denemeler sürer; servis dönünce havale kendiliğinden tamamlanır. Sonucu belirsiz FAST denemeleri için de aynısı geçerlidir.
- **4xx:** Tekrar denemek sonucu değiştirmez (ör. capture'a "bu bloke serbest bırakılmış" cevabı). Saga `MANUAL_REVIEW`'da durur, `attentionRequired=true` olur, `ERROR` loglanır. Müşteri `PENDING` görür. Bir insan durumu inceler; V1'de bunun için API yoktur, müdahale veritabanından yapılır.

## 5. Idempotency

Tüm iç çağrılarda kimlik `transferId`'dir (UUID, `transfer` üretir) ve adresin içindedir.

### 5.1 Aynı havale iki kez gelirse

`POST /transfers` için `Idempotency-Key` başlığı zorunludur.

| Durum | Cevap |
|---|---|
| Yeni anahtar | `202`, yeni `transferId` |
| Aynı anahtar, aynı içerik | `202`, **ilk** `transferId` ve güncel durum; yeni saga başlamaz |
| Aynı anahtar, farklı içerik | `409 IDEMPOTENCY_KEY_REUSED` |
| Anahtar yok | `400` |

Eş zamanlı iki istekte de tek saga oluşur; bunu veritabanındaki unique kısıt garanti eder. Farklı anahtarla gelen aynı içerik **yeni** bir havaledir: müşteri aynı kişiye aynı tutarı bilerek iki kez gönderebilir.

### 5.2 Katılımcı aynı çağrıyı iki kez alırsa

- İlk çağrıda verilen karar saklanır, sonraki çağrılara **aynı cevap** döner. İş ikinci kez yapılmaz. Tek istisna blokedir: capture ya da release araya girdiyse bloke isteği güncel duruma göre cevaplanır (5.3).
- **Ret kararı da saklanır.** Saklanmasaydı şu olabilirdi: ilk FAST isteği yolda gecikir, ikincisi reddedilir, bloke kalkar, sonra ilk istek ulaşıp kabul edilir. Para gider ama hesaptan düşmez. Aynı risk yetersiz bakiye reddi için de geçerlidir: gecikmiş istek sahipsiz bir bloke bırakır.
- Aynı `transferId` farklı içerikle gelirse `409 IDEMPOTENCY_CONFLICT` döner ve mevcut kayıt değişmez.
- `503` karar değildir, saklanmaz.

### 5.3 Telafi asıl işlemden önce ulaşırsa

Bloke isteği timeout olup yolda gecikebilir ve release ondan önce varabilir. `account` şöyle davranır:

1. Tanımadığı bir `transferId` için release gelirse `RELEASED` durumunda boş bir bloke kaydı (mezar taşı) yazar ve `200` döner.
2. Bloke isteği sonradan ulaşınca bu kaydı görür, para bloke etmez ve `409 HOLD_ALREADY_RELEASED` döner.

| Mevcut bloke durumu | Bloke isteği | Capture | Release |
|---|---|---|---|
| Kayıt yok | `HELD` ya da `REJECTED` yazar | `404` | `RELEASED` yazar, `200` |
| `HELD` | `200`, etkisiz | `CAPTURED` olur, `200` | `RELEASED` olur, `200` |
| `REJECTED` | Aynı `422` | `409` | `200`, etkisiz |
| `CAPTURED` | `200`, etkisiz | `200`, etkisiz | `409` |
| `RELEASED` | `409` | `409` | `200`, etkisiz |

`RELEASED` kaydına gelen bloke isteğinde içerik karşılaştırılmaz; cevap her zaman `409 HOLD_ALREADY_RELEASED` olur, çünkü mezar taşında karşılaştırılacak içerik yoktur.

Bakiye değişikliği ile bloke durumu aynı veritabanı transaction'ında, satır kilidiyle yazılır.

## 6. Çökme ve devam etme

### 6.1 Çalışma modeli

1. Orchestrator, zamanı gelen saga'yı veritabanından `FOR UPDATE SKIP LOCKED` ile alır ve 30 saniyelik süreli kilit (lease) yazar.
2. Uzak çağrıdan **önce** denemeyi `saga_attempt` tablosuna `STARTED` olarak yazar ve commit eder.
3. Uzak çağrıyı yapar. Bu sırada açık veritabanı transaction'ı yoktur.
4. Sonucu ve yeni adımı tek transaction'da yazar, kilidi yeniler, sıradaki adıma geçer.

Kilit süresi en uzun denemeden (FAST'te sorgu + gönderim, 12 sn) uzundur. Kilidini kaybetmiş bir işçi geç kalan sonucu yazamaz; satırdaki `version` kontrolü bunu engeller. Aynı model birden fazla `transfer` örneğiyle de çalışır.

### 6.2 Karşı bankaya istek gönderirken çökme

Yeniden başlayan orchestrator, kilidi dolmuş saga'yı alır ve sonucu yazılmamış `STARTED` denemeyi görür. Çökmenin tam yerini bilemez, bilmesi de gerekmez:

| Çökme anı | Karşı bankada | Yeniden başlayınca |
|---|---|---|
| Deneme yazıldı, istek çıkmadı | Ödeme yok | `GET` → `404` → aynı kimlikle gönder |
| İstek çıktı, cevap gelmedi | Belirsiz | `GET` → sonuca göre ilerle |
| `ACCEPTED` geldi, veritabanına yazılamadı | Ödeme var | `GET` → `ACCEPTED` → capture |

Yani yarım kalan deneme `UNKNOWN` sayılır ve 4.3 uygulanır. Kör yeniden gönderim de release de yapılmaz.

Diğer adımlarda yarım kalan deneme aynı kimlikle tekrarlanır; 5.2 bunu güvenli kılar. Devam etme, yeniden başladıktan en geç 30 saniye sonra (kilit süresi) başlar.

## 7. API sözleşmeleri

OpenAPI 3.1 dosyaları `contracts/` altındadır ve koddan önce yazılır. Hatalar RFC 9457 `application/problem+json` biçimindedir ve makinenin okuyacağı bir `code` alanı taşır. Tutarlar JSON'da metindir (`"1250.00"`).

| Servis | Uç nokta | Başarı | İş hataları |
|---|---|---|---|
| transfer | `POST /transfers` | `202` | `400`, `409 IDEMPOTENCY_KEY_REUSED` |
| transfer | `GET /transfers/{transferId}` | `200` | `404` |
| fraud | `PUT /fraud-checks/{transferId}` | `200` | `422 FRAUD_LIMIT_EXCEEDED`, `422 FRAUD_BLACKLISTED` |
| account | `PUT /holds/{transferId}` | `200` | `422 INSUFFICIENT_FUNDS`, `422 ACCOUNT_NOT_FOUND`, `409 HOLD_ALREADY_RELEASED` |
| account | `POST /holds/{transferId}/capture` | `200` | `404`, `409` |
| account | `POST /holds/{transferId}/release` | `200` | `409` |
| account | `GET /accounts/{iban}` | `200` | `404` |
| fast-gateway | `PUT /payments/{transferId}` | `200 ACCEPTED` | `422 RECEIVER_ACCOUNT_CLOSED`, `422 FAST_REJECTED` |
| fast-gateway | `GET /payments/{transferId}` | `200` (`ACCEPTED` ya da `REJECTED`) | `404` |
| notification | `PUT /notifications/{transferId}` | `200` | yok |

- İçerik alan her `PUT`, farklı içerikle tekrarlanırsa `409 IDEMPOTENCY_CONFLICT`, geçersiz içerikte `400` döner.
- Her servis `/actuator/health` sunar.
- Bir havalenin tek sonucu olduğundan tek bildirimi olur.

**Simülatör davranışı:** `PUT /simulator/behaviors/{receiverIban}` gövdesi `mode` ve isteğe bağlı `times` alır (`times` dolunca `ACCEPT`'e döner). Yalnızca testler ve demo kullanır, `transfer` bu adresi çağırmaz.

| `mode` | Davranış |
|---|---|
| `ACCEPT` (varsayılan) | Kabul eder |
| `REJECT` | `RECEIVER_ACCOUNT_CLOSED` ile reddeder |
| `UNAVAILABLE` | `503 TEMPORARILY_UNAVAILABLE` döner, işlemez |
| `ACCEPT_NO_RESPONSE` | Kabul eder, kaydeder, cevap vermez |
| `DROP_NO_RESPONSE` | Kaydetmez, cevap vermez |

## 8. Veri modeli

| Veritabanı | Tablo | Önemli alanlar ve kısıtlar |
|---|---|---|
| transfer | `transfer` | `id`, `idempotency_key` (unique), IBAN'lar, `amount`, `status`, `failure_code`, `notification_status` |
| transfer | `saga` | `transfer_id`, `step`, `attempt_count`, `next_attempt_at`, `locked_until`, `version`, `attention_required` |
| transfer | `saga_attempt` | `transfer_id`, `step`, `attempt_no`, `outcome` (`STARTED` ya da 4.1'deki sınıf), zamanlar |
| account | `account` | `iban`, `balance`, `held`; `CHECK (held >= 0 AND balance >= held)` |
| account | `hold` | `transfer_id` (PK), `iban`, `amount`, `state`; mezar taşında `iban` ve `amount` boştur |
| fraud | `fraud_check`, `blacklist` | `transfer_id` (PK), karar; kara listedeki IBAN |
| fast-gateway | `payment`, `behavior` | `transfer_id` (PK), karar; simülatör ayarı |
| notification | `notification` | `transfer_id` (PK), sonuç, içerik |

Tutarlar `NUMERIC(19,2)`, zamanlar `TIMESTAMPTZ`. Kullanılabilir bakiye = `balance - held`. Capture ikisini de düşürür, release yalnızca `held`'i düşürür.

## 9. Teknoloji

- Java 25, Spring Boot 4.1.2 (Web MVC, `RestClient`, JDBC, Flyway, Validation, Actuator), PostgreSQL 18
- Maven 3.9 wrapper, çok modüllü. Üst `pom.xml` yalnızca sürüm ve plugin yönetir.
- Test: JUnit, AssertJ, Awaitility, Testcontainers 2 (sürümleri Spring Boot yönetir), WireMock (kararlı 3.x)
- Biçimlendirme: Spotless + google-java-format
- Yerel ortam: Docker Compose; servis başına bir PostgreSQL konteyneri

## 10. Komutlar

```bash
./mvnw clean verify                          # derleme, biçim kontrolü, tüm testler (Docker gerekir)
./mvnw test                                  # yalnızca birim testleri
./mvnw -pl transfer verify                   # tek servisin testleri
./mvnw -pl transfer verify -Dit.test=FastTimeoutIT -DfailIfNoSpecifiedTests=false
./mvnw -pl e2e-tests -am verify              # uçtan uca testler
./mvnw spotless:apply                        # biçimlendir
docker compose up --build -d --wait          # beş servis + beş veritabanı
docker compose down -v                       # durdur, veriyi sil
```

## 11. Proje yapısı

```
pom.xml                  üst POM
compose.yaml             yerel ortam
contracts/               transfer.yaml, account.yaml, fraud.yaml, fast-gateway.yaml, notification.yaml
transfer/                orchestrator
  src/main/java/com/bank/transfer/
    api/                 controller, istek/cevap kayıtları, hata çevirisi
    saga/                durum makinesi, işçi, tekrar deneme politikası
    client/              dört katılımcının istemcisi, cevap sınıflandırma
    persistence/         JdbcClient repository'leri
  src/main/resources/db/migration/
  src/test/java/         *Test (birim), *IT (entegrasyon)
account/  fraud/  fast-gateway/  notification/    aynı düzen, saga ve client olmadan
e2e-tests/               gerçek beş servisle senaryolar; üretim kodu içermez
```

Ortak Java modülü yoktur. `transfer`, katılımcıların istek ve cevap kayıtlarını kendi paketinde tanımlar; uyumu sözleşme testleri korur.

## 12. Kod stili

```java
/** Uzak çağrının sonucu; saga'nın sonraki adımını yalnızca bu tip belirler. */
public sealed interface CallOutcome {
  record Success() implements CallOutcome {}
  record Rejected(String code) implements CallOutcome {}
  record NotProcessed(String reason) implements CallOutcome {}
  record Unknown(String reason) implements CallOutcome {}
}

SagaDecision afterFastSend(CallOutcome outcome, AttemptHistory history) {
  return switch (outcome) {
    case Success() -> SagaDecision.moveTo(CAPTURE);
    case Rejected(var code) when FAST_REJECTION_CODES.contains(code) ->
        SagaDecision.compensate(REJECTED, code);
    case Rejected(var code) -> SagaDecision.manualReview(code);
    case NotProcessed(var reason) when history.allNotProcessed() && history.exhausted() ->
        SagaDecision.compensate(FAILED, "FAST_UNAVAILABLE");
    case NotProcessed(var reason) -> SagaDecision.retryLater();
    case Unknown(var reason) -> SagaDecision.retryLater();
  };
}
```

- Karar mantığı saf fonksiyondur: HTTP, veritabanı ve saat içermez; Spring olmadan test edilir.
- Değişmez veriler `record`, kapalı kümeler `sealed` ya da `enum`. `switch`'te `default` yazılmaz; yeni durum eklenince derleyici uyarır.
- Kurucu üzerinden bağımlılık verilir. Lombok yoktur. Zaman `Clock` ile alınır.
- Para `BigDecimal`'dır, `compareTo` ile karşılaştırılır.
- Kod ve API adları İngilizce, dokümanlar Türkçedir.

## 13. Test stratejisi

| Seviye | Neyi kanıtlar | Nasıl |
|---|---|---|
| Birim | Karar tablosu (4.2), bekleme hesabı, IBAN ve tutar kuralları | JUnit, Spring yok |
| Katılımcı entegrasyonu | Idempotency, bloke durum tablosu (5.3), eş zamanlılık | Gerçek PostgreSQL (Testcontainers) |
| Orchestrator entegrasyonu | Tüm hata senaryoları, çökmeden devam | Gerçek PostgreSQL + WireMock'lu katılımcılar |
| Sözleşme | Servis cevapları ve WireMock taklitleri `contracts/` ile uyumlu | OpenAPI doğrulaması |
| Uçtan uca | Mutlu yol ve kritik hatalar gerçek beş servisle | Testcontainers, simülatör modları, konteyner öldürme |

- 14. bölümdeki her kriterin en az bir testi olur ve test adında kriter numarası geçer (`ac12_...`). Yüzde kapsam hedefi yerine bu izlenir.
- H2 kullanılmaz. Testlerde sabit `sleep` yerine Awaitility kullanılır.
- Sözleşme testleri `contracts/` şemalarını `com.networknt:json-schema-validator` ile doğrular (gerekçe: `tasks/plan.md`).

## 14. Başarı kriterleri

Aksi yazmıyorsa başlangıç: bakiye 1.000,00, bloke 0, havale tutarı 100,00. "FAST'e gitmedi" ifadesi, karşı bankaya hiç `PUT` yapılmadı demektir.

### Mutlu yol ve giriş kontrolü

- **AC-01** Tüm servisler sağlıklıyken `POST /transfers` `202` döner, 5 sn içinde `status=COMPLETED` olur. Bakiye 900,00, bloke 0, karşı bankada bir `ACCEPTED` ödeme, bir başarı bildirimi vardır.
- **AC-02** Geçersiz IBAN, aynı gönderen ve alıcı, sıfır ya da negatif tutar, üç ondalıklı tutar ve eksik `Idempotency-Key` `400` alır; kayıt oluşmaz.

### İş retleri

- **AC-03** Tutar 50.000,01 ise `REJECTED` / `FRAUD_LIMIT_EXCEEDED`; bloke isteği hiç yapılmaz. Tam 50.000,00 fraud'dan geçer.
- **AC-04** Alıcı kara listedeyse `REJECTED` / `FRAUD_BLACKLISTED`; bloke isteği hiç yapılmaz.
- **AC-05** Tutar 1.000,01 ise `REJECTED` / `INSUFFICIENT_FUNDS`; FAST'e gitmedi, release çağrılmadı, bakiye değişmedi.
- **AC-06** Gönderen hesap yoksa `REJECTED` / `ACCOUNT_NOT_FOUND`; FAST'e gitmedi.
- **AC-07** Karşı banka reddederse `REJECTED` / `RECEIVER_ACCOUNT_CLOSED`; release bir kez uygulanır, bakiye 1.000,00, bloke 0, başarısızlık bildirimi vardır.

### Geçici hatalar

- **AC-08** Fraud iki kez `503` dönüp düzelirse havale `COMPLETED` olur; fraud'a üç çağrı yapılmıştır.
- **AC-09** Fraud'a hiç bağlanılamazsa 4 denemeden sonra `FAILED` / `FRAUD_UNAVAILABLE`; bloke isteği yapılmaz.
- **AC-10** Bloke 4 denemede de `503` alırsa release çağrılır, sonra `FAILED` / `ACCOUNT_UNAVAILABLE`; FAST'e gitmedi.
- **AC-11** Karşı banka 5 denemede de `503` döner ya da bağlantıyı reddederse release yapılır, `FAILED` / `FAST_UNAVAILABLE`, bakiye 1.000,00, bloke 0.
- **AC-12** Denemeler arasındaki bekleme 4.4'teki değerlerin ±%20 aralığındadır.

### Timeout ve belirsizlik

- **AC-13** Bloke konur ama cevabı kaybolursa ikinci deneme başarılı olur; bloke toplamı 100,00'dır, 200,00 değil.
- **AC-14** Karşı banka kabul edip cevap vermezse (`ACCEPT_NO_RESPONSE`) orchestrator sorgular, `COMPLETED` olur; karşı bankada tek ödeme vardır, bakiye 900,00.
- **AC-15** İstek karşı bankada kaybolursa (`DROP_NO_RESPONSE`, `times=1`) sorgu `404` alır, ödeme aynı `transferId` ile yeniden gönderilir, `COMPLETED` olur.
- **AC-16** Bir timeout'tan sonra karşı banka sürekli `503` dönerse 5 denemeden sonra da release **yapılmaz**; `status=PENDING`, bloke 100,00.
- **AC-17** AC-16 durumunda 10. başarısız denemede `attentionRequired=true` olur. Karşı banka düzelince havale müdahalesiz tamamlanır.
- **AC-18** Timeout'tan sonra sorgu `REJECTED` dönerse release yapılır ve `REJECTED` olur.
- **AC-19** FAST'ten `TEMPORARILY_UNAVAILABLE` kodu taşımayan `503` ya da `500` gelirse sonuç belirsiz sayılır: sıradaki deneme `GET` ile başlar.

### Pivottan sonrası ve telafi hataları

- **AC-20** Capture 12 kez `503` alıp düzelirse havale `COMPLETED` olur, bakiye bir kez düşer, release hiç çağrılmaz.
- **AC-21** Capture uygulanır ama cevabı kaybolursa tekrar denenir; bakiye 900,00'dır, 800,00 değil.
- **AC-22** Capture `409` alırsa saga `MANUAL_REVIEW`'da durur, `attentionRequired=true`, `status=PENDING`; yeni deneme yapılmaz.
- **AC-23** Karşı banka reddettikten sonra release 12 kez `503` alıp düzelirse 10. denemede `attentionRequired=true` olur, sonunda bloke 0 ve `status=REJECTED` olur. Release bitene kadar `status=PENDING` kalır.
- **AC-24** Bildirim servisi kapalıysa `status=COMPLETED` beklemeden görünür; 10 denemeden sonra `notificationStatus=FAILED`, bakiye 900,00 kalır.

### Idempotency

- **AC-25** Aynı anahtar ve içerikle art arda iki istek aynı `transferId`'yi alır; bakiye bir kez düşer.
- **AC-26** Aynı anahtarla eş zamanlı 20 istek tek havale ve tek saga oluşturur.
- **AC-27** Aynı anahtar farklı tutarla gelirse `409 IDEMPOTENCY_KEY_REUSED`; ilk havale etkilenmez.
- **AC-28** Dört katılımcının her birinde aynı çağrı iki kez yapılınca iki cevap aynıdır ve etki bir kez oluşur. Capture ve release dahildir.
- **AC-29** Yetersiz bakiye reddinden sonra hesaba para gelse de aynı `transferId` ile bloke isteği yine `422` alır. Karşı bankanın reddi için de aynısı geçerlidir.
- **AC-30** Release blokeden önce ulaşırsa `200` alır; sonradan gelen bloke isteği `409 HOLD_ALREADY_RELEASED` alır, bloke 0 kalır.
- **AC-31** Aynı `transferId` için eş zamanlı bloke ve release hangi sırayla işlenirse işlensin sonunda bloke 0'dır.
- **AC-32** Bakiye 1.000,00 iken 100,00'lık eş zamanlı 20 farklı bloke isteğinin tam 10'u başarılı olur; bakiye hiçbir an eksiye düşmez.

### Çökme

- **AC-33** Orchestrator FAST isteği sırasında öldürülür ve ödeme karşı bankada kabul edilmiştir. Yeniden başlayınca ilk çağrı `GET`'tir, ikinci `PUT` yapılmaz, havale `COMPLETED` olur.
- **AC-34** Orchestrator FAST isteği ulaşmadan öldürülür. Yeniden başlayınca `GET` `404` alır, aynı `transferId` ile `PUT` yapılır, karşı bankada tek ödeme oluşur.
- **AC-35** Orchestrator beş adımın ve release'in her birinde, deneme `STARTED` yazıldıktan sonra öldürülür. Yeniden başladıktan sonraki 30 sn içinde devam eder ve çökmesiz akışla aynı sonuca varır.
- **AC-36** İki `transfer` örneği aynı veritabanıyla çalışırken 50 havalenin hepsi tamamlanır; her birinin karşı bankada tek ödemesi vardır.

### Genel tutarlılık

- **AC-37** Karışık simülatör modlarıyla 100 havale çalıştırılıp hepsi sonuçlandığında: `ACCEPTED` ödemeler ile `CAPTURED` blokeler birebir eşleşir, `HELD` bloke kalmaz, bakiyedeki toplam düşüş kabul edilen ödemelerin toplamına eşittir.
- **AC-38** Tüm servis cevapları ve orchestrator testlerindeki taklit cevaplar `contracts/` şemalarına uyar.

## 15. Sınırlar

**Her zaman**
- Sözleşmeyi koddan önce değiştir; davranış değişince bu spec'i güncelle.
- Uzak çağrıdan önce denemeyi commit et; uzak çağrı sırasında veritabanı transaction'ı açık tutma.
- Commit'ten önce `./mvnw clean verify` çalıştır.
- Loglarda `transferId` bulunsun, IBAN maskelensin.

**Önce sor**
- Yeni bağımlılık eklemek ya da sürüm değiştirmek
- Uygulanmış bir Flyway dosyasından sonra şemayı değiştirmek
- 4.4'teki sayıları, saga adımlarını ya da durumlarını değiştirmek

**Asla**
- Sonucu belirsiz bir FAST denemesi varken release yapma.
- Servisler arasında ortak Java kütüphanesi ya da ortak veritabanı kullanma.
- Para için `double` ya da `float` kullanma.
- Başarısız testi silerek ya da devre dışı bırakarak derlemeyi geçirme.
- Depoya parola ya da gizli bilgi koyma (yerel Compose'un örnek parolaları hariç).

## 16. Kapsam dışı (V1'de yok)

| Konu | Not |
|---|---|
| Circuit breaker, bulkhead, rate limit | İstek gereği. Tekrarlar yalnızca bekleme süreleriyle seyreltilir. |
| Outbox / CDC, mesajlaşma | İstek gereği. Servisler yalnızca REST ile konuşur. |
| Raporlama, kimlik doğrulama, Kubernetes | İstek gereği. Kimlik doğrulama olmadığından sistem dışarıya açılmamalıdır. |
| Gerçek FAST entegrasyonu | İstek gereği. Gerçek karşı taraf, ödeme kimliğine göre tekilleştirme ve sorgulama sunmuyorsa 4.3 yeniden tasarlanmalıdır. |
| `MANUAL_REVIEW` için operatör API'si | Kimlik doğrulama olmadan açılması güvenli değildir. |
| Havale iptali, ileri tarihli havale | İstekte yok. |

## 17. Karara bağlanan sorular

Açık soru yok. 2026-12-22'de onaylananlar:

1. Bildirim başarısız havalede de gider.
2. Timeout'tan sonra karşı banka ne kadar geç dönerse dönsün, sorgu `404` alırsa ödeme aynı kimlikle yeniden gönderilir; süre sınırı yoktur.
3. `POST /transfers` hemen `202` döner, sonuç `GET /transfers/{transferId}` ile sorgulanır.
