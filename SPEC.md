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
| Outbox / CDC, mesajlaşma | V1'de servisler yalnızca REST ile konuşur. Bildirim için 18. bölümle geliyor. |
| Raporlama, kimlik doğrulama, Kubernetes | İstek gereği. Kimlik doğrulama olmadığından sistem dışarıya açılmamalıdır. |
| Gerçek FAST entegrasyonu | İstek gereği. Gerçek karşı taraf, ödeme kimliğine göre tekilleştirme ve sorgulama sunmuyorsa 4.3 yeniden tasarlanmalıdır. |
| `MANUAL_REVIEW` için operatör API'si | Kimlik doğrulama olmadan açılması güvenli değildir. |
| Havale iptali, ileri tarihli havale | İstekte yok. |

## 17. Karara bağlanan sorular

V1 için açık soru yok; 18. bölümün kararları 18.8'de, 19. bölümünkiler 19.8'dedir. 2026-12-22'de onaylananlar:

1. Bildirim başarısız havalede de gider.
2. Timeout'tan sonra karşı banka ne kadar geç dönerse dönsün, sorgu `404` alırsa ödeme aynı kimlikle yeniden gönderilir; süre sınırı yoktur.
3. `POST /transfers` hemen `202` döner, sonuç `GET /transfers/{transferId}` ile sorgulanır.

## 18. Değişiklik: Bildirimin Kafka üzerinden gitmesi

Durum: onaylandı (2026-12-23), henüz uygulanmadı.

Bu bölüm 1-17'yi ve `SPEC-temporal.md`'yi değiştirir. Çelişirlerse bu bölüm geçerlidir; burada yazmayan her şey oradaki gibidir. Uygulanana kadar 1-17 çalışan sistemi anlatır.

### 18.1 Amaç

`transfer`, `notification`'ı artık çağırmaz. Havale sonuçlanınca `transfer` kendi veritabanına bir olay yazar, Debezium bu olayı Kafka'ya taşır, `notification` Kafka'dan okuyup müşteriye bildirir.

Kazanç: `notification` ne kadar kapalı kalırsa kalsın havale bundan etkilenmez ve bildirim kaybolmaz. Bugün 10 denemeden sonra (yaklaşık 14 dakika) bildirimden vazgeçiliyor.

### 18.2 Bugünkü ve yeni akış

```mermaid
flowchart LR
    subgraph bugun["Bugün"]
        T1[transfer] -->|"PUT /notifications/{id}"| N1[notification]
    end
    subgraph yeni["Yeni"]
        T2[transfer] -->|"durum + olay, tek transaction"| DB[("transfer-db<br/>outbox tablosu")]
        DB -->|WAL| D[Debezium]
        D --> K["Kafka<br/>transfer.events"]
        K --> N2[notification]
        N2 --> NDB[(notification-db)]
    end
```

Fraud, bloke, FAST, capture ve release REST ile kalır. Saga'nın bunların sonucuna göre karar vermesi gerekir; bildirimin sonucuna göre karar vermez.

### 18.3 Yeni davranış

#### 18.3.1 Olayın yazılması (`transfer`)

- Havalenin sonucu (`COMPLETED`, `REJECTED`, `FAILED`) ile `outbox` satırı **aynı transaction'da** yazılır. Biri olmadan diğeri olmaz.
- "Ödeme onaylandı", paranın hesaptan düştüğü (capture) ve `status=COMPLETED` olduğu andır. Karşı bankanın kabulü tek başına yetmez; capture henüz yapılmamıştır.
- Bir havalenin tek olayı olur. Aynı activity ikinci kez çalışırsa ikinci satır oluşmaz (`aggregateid` benzersizdir).
- `transfer` Kafka'yı tanımaz: Kafka bağımlılığı ve ayarı yoktur. Kafka ya da Debezium kapalıyken havaleler tamamlanır.

`outbox` tablosu Debezium'un varsayılan kolonlarını kullanır:

| Kolon | Değer |
|---|---|
| `id` (UUID, PK) | Olayın kimliği |
| `aggregatetype` | `transfer`; topic adını belirler |
| `aggregateid` (benzersiz) | `transferId`; Kafka mesajının anahtarı olur |
| `type` | `TransferFinished` |
| `payload` (`jsonb`) | Olayın içeriği |
| `created_at` | Yazılma zamanı |

Satırlar silinmez. Debezium'un okuma konumu kaybolursa olaylar bu tablodan yeniden üretilebilir. Eski satırların temizlenmesi kapsam dışıdır (18.7).

#### 18.3.2 Olay

Topic `transfer.events`, 3 partition. Sözleşme: `contracts/transfer-events.schema.json` (JSON Schema 2020-12).

```json
{
  "transferId": "7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34",
  "senderIban": "TR060006200000000000001001",
  "receiverIban": "TR540006400000000000002001",
  "amount": "100.00",
  "outcome": "COMPLETED",
  "failureCode": null,
  "occurredAt": "2026-12-23T09:15:30Z"
}
```

- Header'lar: `id` (olayın kimliği) ve `eventType` (`TransferFinished`).
- `outcome` ve `failureCode` bugünkü bildirim isteğindeki anlamlarını korur.
- Olay açık IBAN ve tutar taşır; bildirim metni bunlardan üretilir. Temporal geçmişinde yine bulunmazlar (AC-41). Kafka'da 7 gün saklanırlar.
- Yeni alan eklenebilir, tüketici tanımadığı alanı yok sayar. Alan silmek ya da anlamını değiştirmek yeni bir `eventType` gerektirir.

#### 18.3.3 Debezium

- Kafka Connect içinde tek connector: `transfer-db`'nin yalnızca `outbox` tablosunu okur, Outbox Event Router ile `transfer.events`'e yazar.
- PostgreSQL'in kendi eklentisi `pgoutput` kullanılır. `transfer-db` `wal_level=logical` ile çalışır; publication'ı Flyway migration'ı oluşturur.
- Connector ayarı depoda durur (`debezium/transfer-outbox.json`). Compose'daki `debezium-connector` servisi bunu `PUT` ile yükler, düşmüşse yeniden başlatır; tekrar çalışması zararsızdır. Servis açık kalır ve sağlık durumu connector'ın çalıştığını gösterir.
- **Debezium uzun süre kapalı kalırsa** PostgreSQL okunmamış WAL'ı saklar ve disk dolabilir, bu da havaleleri durdurur. Bu yüzden `max_slot_wal_keep_size=1GB` verilir. Sınır aşılırsa slot geçersiz olur ve connector yeniden kurulmalıdır; olaylar `outbox` tablosundan yeniden üretilir.

#### 18.3.4 Olayın okunması (`notification`)

- `PUT /notifications/{transferId}` kaldırılır. Servis yalnızca Kafka'dan beslenir; HTTP'de sadece `/actuator/health` kalır (port 8482).
- Consumer group `notification`. Kaydı olmayan grup en baştan okur.
- Okuma konumu, bildirim veritabanına yazıldıktan **sonra** ilerletilir.

Aynı olay birden çok kez gelebilir: Debezium ve Kafka hata sonrası **en az bir kez** teslim eder. Tekrarlar bugünkü gibi `transfer_id` birincil anahtarıyla elenir.

| Durum | Davranış |
|---|---|
| Aynı içerikle tekrar | Yok sayılır, ikinci bildirim oluşmaz |
| `notification-db` kapalı | Düzelene kadar denenir (1 sn'den 30 sn'ye büyüyen arayla); mesaj atlanmaz |
| Okunamayan ya da sözleşmeye uymayan mesaj | Denenmeden `transfer.events.notification.dlt` topic'ine gider, hata loglanır, sıradaki mesaja geçilir |
| Aynı `transferId`, farklı içerik | İlk kayıt korunur, mesaj DLT'ye gider |
| Tanınmayan `eventType` | Uyarı loglanıp atlanır |

Broker topic'i kendiliğinden açmaz; `transfer.events.notification.dlt`'yi ilk hatalı mesajda `notification` açar. DLT'deki mesaj özgün içeriğini ve header'larını korur, dolayısıyla maskesiz IBAN taşır.

#### 18.3.5 `notificationStatus` kaldırılır

`transfer` bildirimin gidip gitmediğini artık bilmez. Alan `GET /transfers/{id}` cevabından, sözleşmeden ve tablodan çıkar. **Bu, API'yi kullananlar için kırıcı bir değişikliktir.** Alanı tutup hep `PENDING` göstermek yanıltıcı olurdu.

#### 18.3.6 Süren havaleler

Workflow'dan bildirim adımı çıkar; son adım sonucun yazılmasıdır. Güncelleme sırasında sürmekte olan havaleler bozulmamalıdır:

- Değişiklik `Workflow.getVersion` ile, sonucun yazılmasından **önce** ayrılır. Kayıtlı `v1-*` geçmişleri oynatılabilir kalır (AC-43), yeni akış için `v2-*` geçmişleri eklenir.
- Sonucu eski kodla yazılmış ama bildirimi gitmemiş bir havale eski yoldan devam eder. O yoldaki `notifyCustomer` activity'si artık HTTP çağırmaz, `outbox`'a yazar; böylece bildirimi kaybolmaz.
- Güncellemede eski `transfer` örnekleri yenileri açılmadan durdurulur.

### 18.4 Teknoloji ve yapı

| Parça | Sürüm | Not |
|---|---|---|
| Kafka | `apache/kafka:4.4.0` | KRaft, tek broker |
| Debezium Connect | `quay.io/debezium/connect:3.8.0.Final` | PostgreSQL 18 ile #59'da kanıtlandı |
| Kafka UI | `ghcr.io/huseyinbabal/kafka-ui:0.1.1` | Yalnızca yerel ortamda, topic'leri izlemek için |
| Spring Kafka | 4.1.2 | Sürümü Spring Boot yönetir; yalnızca `notification`'da |
| Testcontainers Kafka | Spring Boot yönetir | Test bağımlılığı |

```text
contracts/transfer-events.schema.json    yeni
contracts/notification.yaml              yalnızca health kalır
debezium/transfer-outbox.json            yeni, connector ayarı
transfer/                                outbox yazımı; NotificationClient silinir
notification/                            Kafka consumer; bildirim API'si silinir
compose.yaml                             kafka, connect ve connector kurulumu eklenir
```

Yerel portlar (yalnızca 127.0.0.1): Kafka `19092`, Connect `18083`, Kafka UI `18080` (`admin`/`admin`). Yaygın `8083`, hisse planındaki `transfer` örneklerine ayrılmıştır.

Komutlar değişmez (`./mvnw clean verify`, `docker compose up -d --build --wait`). Akışı elle izlemek için:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic transfer.events --from-beginning
curl -s localhost:18083/connectors/transfer-outbox/status
```

### 18.5 Başarı kriterleri

Değişenler:

- **AC-01** Bildirim, havale `COMPLETED` olduktan sonraki 10 sn içinde oluşur. Kalan kısım aynıdır.
- **AC-24** Kalkar, yerine AC-54 gelir.
- **AC-28** Üç REST katılımcısı için geçerlidir. `notification`'ın karşılığı AC-55'tir.
- **AC-35** "Beş adım" yerine dört uzak adım ve sonucun yazılması.
- **AC-38** Yazılan ve okunan olaylar da sözleşme şemasına uyar.

Yeniler:

- **AC-52** Tamamlanan, reddedilen ve başarısız havalelerin her biri için `transfer.events`'te doğru sonuçlu tek olay ve bir bildirim oluşur.
- **AC-53** Durum ile olay birlikte yazılır: olay yazılamazsa durum da değişmez. Sonucu yazan activity iki kez çalışırsa tek olay oluşur.
- **AC-54** `notification` kapalıyken 20 havale `COMPLETED` olur. Servis açılınca 20 bildirimin hepsi, birer kez oluşur.
- **AC-55** Aynı olay iki kez gelirse tek bildirim oluşur. `notification`, bildirimi yazıp okuma konumunu ilerletmeden öldürülürse de sonuç aynıdır.
- **AC-56** Kafka ya da Debezium kapalıyken havaleler `COMPLETED` olur. Açılınca bekleyen bildirimler müdahalesiz gider.
- **AC-57** Bozuk bir mesaj DLT'ye gider ve arkasındaki geçerli mesajların bildirimi gecikmez.
- **AC-58** `notification-db` kapalıyken gelen olay kaybolmaz ve DLT'ye gitmez; veritabanı açılınca bildirim oluşur.
- **AC-59** Connector ilk kez kurulmadan önce yazılmış olaylar da Kafka'ya ulaşır.
- **AC-60** `v1-*` geçmişleri güncel kodla oynatılabilir. Sonucu eski kodla yazılıp bildirimi gitmemiş havalenin bildirimi gider.

**Test düzeyi:** `transfer` testleri Kafka'sız çalışır ve `outbox` satırına bakar. `notification` testleri gerçek Kafka kullanır (Testcontainers). Debezium yalnızca `e2e-tests`'te açılır: AC-01, AC-52, AC-54, AC-56 ve AC-59.

### 18.6 Riskler

- **Belgede yazmayan iki davranış:** Debezium'un PostgreSQL 18 ile çalıştığı ve connector'dan önce yazılmış satırları gönderdiği (AC-59) belgede açıkça geçmiyor. İkisi de #59'daki uçtan uca testle kanıtlandı; Debezium sürümü değişirse bu test belirleyicidir.
- **Bekleyen bildirim görünmez:** `notificationStatus` kalkınca biriken mesajlar yalnızca consumer lag'den ve DLT'den anlaşılır. Alarm kurulması kapsam dışıdır.
- **Kaynak:** Kafka ve Connect iki JVM daha demektir; yerel ortam ve uçtan uca testler ağırlaşır.
- **#19 ile çakışma:** Bekletilen dal aynı e2e dosyalarını değiştiriyor. Hangisi sonra birleşirse uyarlanır.

### 18.7 Sınırlar

15. bölüme ekler:

- **Her zaman:** Olay şemasını koddan önce değiştir. Olayı, anlattığı değişiklikle aynı transaction'da yaz.
- **Önce sor:** Yeni topic ya da ikinci connector eklemek.
- **Asla:** `transfer`'den Kafka'ya doğrudan yazma; veritabanı ile Kafka birlikte commit edilemez. Okuma konumunu bildirim yazılmadan ilerletme.

Kapsam dışı: gerçek SMS ya da e-posta, `notification`'dan `transfer`'e geri bildirim, bildirim sorgulama API'si, DLT'yi yeniden işleme aracı, `outbox` temizliği, Schema Registry, Kafka kimlik doğrulaması ve çoklu broker, diğer adımların asenkron yapılması.

**`SPEC-hisse.md`'ye etkisi:** 4.4'teki `PUT /stock-order-notifications/{orderId}` ucu açılmaz. Hisse emrinin sonucu da aynı `outbox` tablosundan, `stock-order.events` topic'iyle gider. #47 ve #49 buna göre güncellendi ve bu değişiklikten sonra yapılır.

### 18.8 Karara bağlanan sorular

1. **Reddedilen ve başarısız havaleler de olay üretir**; yalnızca onaylananlar gitseydi müşteri reddi öğrenemezdi.
2. **`notificationStatus` API'den kalkar** (18.3.5).
3. **Olaylar yalnızca `transfer-db`'den gelir.** Havalenin sonucunu yalnızca `transfer` bilir; `fast-gateway` karşı bankayı temsil eder.

## 19. Değişiklik: Servisler arası iletişimin gRPC olması

Durum: uygulandı (2026-12-23).

Bu bölüm 1-18'i ve `SPEC-temporal.md`'yi değiştirir. Çelişirlerse bu bölüm geçerlidir; burada yazmayan her şey oradaki gibidir.

### 19.1 Amaç

Müşteri `transfer` ile REST üzerinden konuşmaya devam eder. `transfer`'in `account`, `fraud` ve `fast-gateway`'e yaptığı çağrılar gRPC olur.

Kazanç: sözleşme koddan ayrı bir belge olmaktan çıkar; istemci ve sunucu kodu aynı `.proto` dosyasından üretilir, uymayan kod derlenmez. İş reddi ile teknik hata ayrı yerlerde taşınır. Hız bir gerekçe değildir; ölçülmedi.

K1-K4, saga adımları, deneme sayıları ve beklemeler (4.4) **değişmez**.

### 19.2 Kapsam

```mermaid
flowchart LR
    M([Müşteri]) -->|REST| T[transfer]
    T -->|gRPC| A[account]
    T -->|gRPC| F[fraud]
    T -->|gRPC| G[fast-gateway]
    T -.->|outbox, Debezium, Kafka| N[notification]
    O([İnsan ve testler]) -->|REST| A
    O -->|REST| G
```

| İletişim | Bugün | Yeni |
|---|---|---|
| Müşteri → `transfer` (`/transfers`) | REST | **REST, değişmez** |
| `transfer` → `account`: bloke, capture, release | REST | gRPC |
| `transfer` → `fraud`: kontrol | REST | gRPC |
| `transfer` → `fast-gateway`: ödeme, sorgu | REST | gRPC |
| `transfer` → `notification` | Kafka (18. bölüm) | Kafka, değişmez |
| `GET /accounts/{iban}`, `PUT /simulator/behaviors/{receiverIban}` | REST | REST; başka servis çağırmaz, insan ve testler kullanır |
| `/actuator/health` | HTTP | HTTP |

gRPC'ye geçen REST uçları geçiş bitince silinir; aynı iş için iki giriş kalmaz.

### 19.3 Yeni davranış

#### 19.3.1 Sözleşme

`contracts/` altında `account.proto`, `fraud.proto` ve `fast_gateway.proto` bulunur. Her servis ihtiyacı olan dosyadan **kendi** kodunu üretir; ortak Java modülü yine yoktur. Üretilen kod depoya girmez.

```protobuf
syntax = "proto3";

package bank.account.v1;

option java_multiple_files = true;
option java_package = "com.bank.account.v1";

service HoldService {
  rpc PlaceHold(PlaceHoldRequest) returns (PlaceHoldResponse);
  rpc CaptureHold(CaptureHoldRequest) returns (CaptureHoldResponse);
  rpc ReleaseHold(ReleaseHoldRequest) returns (ReleaseHoldResponse);
}

message PlaceHoldRequest {
  string transfer_id = 1;  // UUID
  string iban = 2;
  string amount = 3;       // "100.00"; tam iki ondalık
}

message PlaceHoldResponse {
  oneof result {
    Placed placed = 1;
    Rejection rejection = 2;
  }

  message Placed {}

  enum Rejection {
    REJECTION_UNSPECIFIED = 0;
    INSUFFICIENT_FUNDS = 1;
    ACCOUNT_NOT_FOUND = 2;
  }
}
// Capture ve release aynı düzendedir.
```

| Servis | Metot | İş sonucu |
|---|---|---|
| `HoldService` | `PlaceHold` | kondu; `INSUFFICIENT_FUNDS`, `ACCOUNT_NOT_FOUND` |
| | `CaptureHold`, `ReleaseHold` | yapıldı |
| `FraudService` | `CheckTransfer` | onay; `FRAUD_LIMIT_EXCEEDED`, `FRAUD_BLACKLISTED` |
| `PaymentService` | `SendPayment` | kabul; `RECEIVER_ACCOUNT_CLOSED`, `FAST_REJECTED` |
| | `GetPayment` | kabul, ret (nedeniyle) ya da **kayıtlı değil** |

- Tutar metindir; `double` ve `float` kullanılmaz.
- Boş `oneof` ve `UNSPECIFIED` geçerli sonuç sayılmaz, çağıran `UNKNOWN` görür. Yeni eklenen, istemcinin tanımadığı bir ret kodu da böyledir.
- Alan numarası değiştirilmez ve silinen numara yeniden kullanılmaz (`reserved`).

#### 19.3.2 Sonuç ve hata nerede taşınır

**Kural:** İş sonucu (ret dahil) başarılı cevabın içindedir. gRPC hata kodu yalnızca iş yapılamadığında kullanılır.

Bunun nedeni, bazı gRPC hata kodlarını servis değil **kütüphanenin kendisi** üretebilmesidir. Ret hata koduyla taşınsaydı, kütüphanenin ürettiği bir hata karşı bankanın reddi sanılıp bloke yanlışlıkla kaldırılabilirdi.

Servisin bilerek döndüğü hata, `google.rpc.ErrorInfo` ayrıntısı taşır (`domain`: `bank.account` gibi, `reason`: aşağıdaki kod). Ayrıntısı olmayan hata servisten gelmiş sayılmaz.

| Durum | Bugün | gRPC |
|---|---|---|
| İş reddi | `422` + kod | `OK`, cevapta ret kodu |
| Ödeme sorgusunda kayıt yok | `404 PAYMENT_NOT_FOUND` | `OK`, "kayıtlı değil" |
| Geçersiz istek | `400 INVALID_REQUEST` | `INVALID_ARGUMENT` + `INVALID_REQUEST` |
| Capture'da bloke yok | `404 HOLD_NOT_FOUND` | `NOT_FOUND` + `HOLD_NOT_FOUND` |
| Aynı kimlik, farklı içerik | `409 IDEMPOTENCY_CONFLICT` | `FAILED_PRECONDITION` + `IDEMPOTENCY_CONFLICT` |
| Bloke durumu uygun değil | `409 HOLD_ALREADY_RELEASED` vb. | `FAILED_PRECONDITION` + aynı kod |
| Veritabanına hiç bağlanılamadı | `503 TEMPORARILY_UNAVAILABLE` | `UNAVAILABLE` + `TEMPORARILY_UNAVAILABLE` |
| Beklenmeyen hata | `500` | `INTERNAL`, ayrıntısız; iç bilgi sızdırmaz |

#### 19.3.3 Cevapların sınıflandırılması (4.1'in yerine)

`transfer` sırayla bakar, ilk uyan geçerlidir:

| # | Ne geldi | Sınıf |
|---|---|---|
| 1 | `OK`, başarı sonucu | `SUCCESS` |
| 2 | `OK`, tanınan ret kodu | `REJECTED` |
| 3 | `UNAVAILABLE` + `TEMPORARILY_UNAVAILABLE` ayrıntısı | `NOT_PROCESSED` |
| 4 | Ayrıntısı olan `INVALID_ARGUMENT`, `NOT_FOUND`, `FAILED_PRECONDITION` | `REJECTED`; bugünkü `400`, `404`, `409` ile aynı işlenir |
| 5 | Bağlantı **hiç kurulamadı**: `UNAVAILABLE` ve neden zincirinde `ConnectException` ya da `UnknownHostException` | `NOT_PROCESSED` |
| 6 | Diğer her şey: `DEADLINE_EXCEEDED`, `CANCELLED`, `INTERNAL`, ayrıntısız `UNAVAILABLE`, `UNIMPLEMENTED`, tanınmayan cevap | `UNKNOWN` |

`UNAVAILABLE` tek başına **hiçbir şey kanıtlamaz**. grpc-java 1.84.1 ile gerçek bağlantılar üzerinde ölçüldü (2026-12-23; Mac'te ve servis imajıyla aynı Linux'ta aynı sonuç):

| Durum | Kod | Nedeninde 5. satırdaki istisna | İstek işlendi mi? |
|---|---|---|---|
| Port kapalı | `UNAVAILABLE` | var | hayır |
| Adres cevap vermiyor, 1 sn | `UNAVAILABLE` | var | hayır |
| Servisin adı çözülmüyor (Compose'da durdurulmuş konteyner) | `UNAVAILABLE` | var | hayır |
| İstek işlendi, sonra bağlantı koptu | `UNAVAILABLE` | **yok** | **evet** |
| Cevap süresi doldu | `DEADLINE_EXCEEDED` | yok | **evet** |
| Sunucu çağrı sırasında kapandı | `CANCELLED` | yok | **evet** |

Yanlış sınıflandırmanın iki yönü eşit değildir. `NOT_PROCESSED`'i `UNKNOWN` saymak havaleyi yavaşlatır; tersi K1'i bozar. Bu yüzden şüphede `UNKNOWN` seçilir.

#### 19.3.4 İstemci

- **Süreler** 4.4'teki gibidir: bağlantı 1 sn; cevap 2 sn, FAST'te 5 sn. gRPC'nin deadline'ı bağlantıyı da kapsar, bu yüzden bağlantı ve cevap süresinin toplamıdır (3 ve 6 sn). Her çağrıda deadline zorunludur; gRPC'nin varsayılanı sınırsız beklemektir.
- **Otomatik tekrar kapalıdır** (`disableRetry`). gRPC bazı çağrıları kendiliğinden yeniden gönderir; her deneme Temporal geçmişinde görünmelidir.
- **Yeniden bağlanma:** Kopan kanal giderek uzayan aralıklarla bağlanmayı dener ve arada gelen çağrıları hemen reddeder. Düzelen servis bu yüzden geç fark edilebilir, FAST'in 5 denemesi boşa gidebilir. İstemci, kanal hata durumundaysa çağrıdan önce beklemeyi sıfırlar (`resetConnectBackoff`) ve bağlantıya bağlantı süresi (1 sn) kadar zaman tanır; bu süre deadline'ın içindedir.
- **Birden çok örnek:** Kanal `dns:///` adresiyle ve `round_robin` ile açılır. gRPC'nin varsayılanı bütün çağrıları tek bağlantıdan, yani tek örneğe gönderir; `account` üç örneğe çıkınca (`SPEC-hisse.md` 4.5) yük dağılmazdı.
- **Havale kimliği loglar için de gider.** Bir client interceptor, `transferId`'yi her çağrının metadata'sına `x-transfer-id` olarak koyar. İş kararı buna dayanmaz; tekilleştirme mesajdaki `transfer_id` iledir. Yeni bir kimlik üretilmez, havalenin kimliği bütün adımlarda ortaktır.

#### 19.3.5 Sunucu

- gRPC kendi portundan yayınlanır, HTTP portu sağlık ve kalan REST uçları için durur:

| Servis | HTTP | gRPC |
|---|---|---|
| `account` | 8182 | 9182 |
| `fraud` | 8282 | 9282 |
| `fast-gateway` | 8382 | 9382 |

- İş mantığı değişmez: gRPC sınıfları, bugünkü controller'lar gibi var olan servis sınıflarını çağırır. Idempotency, bloke tablosu (5.3) ve doğrulama kuralları aynıdır.
- `ACCEPT_NO_RESPONSE` ve `DROP_NO_RESPONSE` modlarında çağrı thread tutmadan cevapsız bırakılır. `UNAVAILABLE` modu, `TEMPORARILY_UNAVAILABLE` ayrıntılı hata döner.
- Bir server interceptor `x-transfer-id`'yi log bağlamına (MDC) yazar; çağrı sırasında yazılan her satır, hata satırları dahil, kimliği `[...]` içinde taşır. Metadata yoksa ya da UUID değilse yok sayılır ve değeri loga yazılmaz. gRPC thread'leri yeniden kullandığı için kimlik her olaydan sonra kaldırılır; kalsaydı bir havalenin kimliği başkasının loguna geçerdi.
- Reflection açıktır; `grpcurl` ile `.proto` dosyası vermeden çağrı yapılabilir. Portlar yalnızca 127.0.0.1'e açılır, TLS ve kimlik doğrulama REST'teki gibi yoktur.

#### 19.3.6 Süren havaleler ve geçiş

- Workflow kodu ve adımları **değişmez**, `getVersion` gerekmez. Activity sonucunun (`StepResult`) Temporal'daki biçimi korunur: ret bugünkü durum sayılarıyla (`422`, `409` vb.) yazılmaya devam eder. `v1-*` ve `v2-*` geçmişleri değişmeden oynatılır.
- Geçiş servis servis yapılır: önce katılımcı gRPC'yi REST'in **yanında** açar, sonra `transfer` o servise gRPC ile gider, en son REST ucu silinir. Her adımda sistem çalışır durumdadır.

### 19.4 Teknoloji ve yapı

| Parça | Sürüm | Not |
|---|---|---|
| `spring-boot-starter-grpc-server` | Spring Boot 4.1.2 yönetir | Katılımcılar için. Spring gRPC 1.1.2, grpc-java 1.84.1, Netty |
| `spring-boot-starter-grpc-client` | Spring Boot 4.1.2 yönetir | `transfer`'in istemcisi için. Kanalları Spring kurar ve kapatır; adres `spring.grpc.client.channel.<ad>.target`, 19.3.4'teki ayarlar `GrpcChannelBuilderCustomizer` ile verilir. Hata sınıflandırması ve yeniden bağlanma bizim kodumuzdur. `grpc-netty` çıkarılır, Temporal'ın da kullandığı `grpc-netty-shaded` (1.84.1) kullanılır. |
| `io.github.ascopes:protobuf-maven-plugin` | 5.1.11, Spring Boot yönetir | `contracts/`'tan kod üretir; `protoc`'u kendisi indirir |

`ErrorInfo` için gereken `proto-google-common-protos` doğrudan ya da dolaylı bağımlılık olarak gelir. WireMock'un başka kullanıcısı kalmazsa kaldırılır.

```text
contracts/account.proto, fraud.proto, fast_gateway.proto    yeni
contracts/account.yaml          hesap sorgusu ve health kalır
contracts/fast-gateway.yaml     simülatör ucu ve health kalır
contracts/fraud.yaml            yalnızca health kalır
account/ fraud/ fast-gateway/   grpc/ paketi eklenir, taşınan controller'lar silinir
transfer/.../client/            ParticipantHttp yerine gRPC istemcisi, yeni sınıflandırma
compose.yaml                    gRPC portları ve adresleri
```

Derleme, test ve Compose komutları değişmez. Elle denemek için (`grpcurl` kurulu olmalıdır):

```bash
grpcurl -plaintext -d '{"transfer_id":"7d0f5c3e-2a4b-4a53-9c1e-0b8f6d1a2c34"}' \
  localhost:9382 bank.fastgateway.v1.PaymentService/GetPayment
```

### 19.5 Başarı kriterleri

Var olan bütün kriterler yeşil kalır; hata senaryoları gRPC karşılıklarıyla sınanır. Değişen:

- **AC-28** Üç gRPC katılımcısı için geçerlidir.
- **AC-38** Olaylar ve kalan REST uçları şemayla doğrulanır. gRPC'nin biçimini üretilen kod, içerik kurallarını (IBAN, tutar, UUID) katılımcı testleri korur.

Yeniler:

- **AC-61** Bir havale boyunca `transfer`'den katılımcılara HTTP/REST isteği gitmez; taşınan REST uçları `404` döner. `/transfers` sözleşmesi bu değişiklikten etkilenmez.
- **AC-62** 19.3.3'teki altı satırın her biri **gerçek ağ bağlantısıyla** sınanır; bellek içi gRPC taşıması bu hataları üretmez.
- **AC-63** Karşı banka ödemeyi kaydettikten sonra bağlantı koparsa havale belirsiz sayılır: bloke kalkmaz, önce sorgu yapılır, tek ödemeyle `COMPLETED` olur.
- **AC-64** FAST kapalıyken gönderilen havale 5 denemeden sonra `FAST_UNAVAILABLE` olur ve bloke kalkar; "bağlanılamadı" belirsizlik sayılmaz.
- **AC-65** Katılımcı 1 dakika kapalı kalıp açılınca sonraki ilk deneme ona ulaşır.
- **AC-66** İki `account` örneği varken çağrılar ikisine de dağılır.
- **AC-67** Kütüphanenin ürettiği hiçbir hata ret sayılmaz: ayrıntısız her gRPC hata kodu için FAST adımında release çağrılmaz.
- **AC-68** `v1-*` ve `v2-*` geçmişleri değişmeden oynatılır; REST'li sürümle başlamış bir havale gRPC'li sürümle tamamlanır.

**Test düzeyi:** Katılımcı testleri gerçek gRPC portuna bağlanır. `transfer` testlerinde WireMock'un yerini, istendiğinde bağlantıyı koparabilen sahte bir gRPC sunucusu alır.

### 19.6 Riskler

- **Sınıflandırma kütüphanenin iç davranışına dayanır.** Neden zincirindeki istisnalar belgelenmiş bir söz değildir; grpc-java sürümü değişince farklı olabilir. AC-62 bunu her derlemede sınar. Neden kaybolursa sonuç `UNKNOWN` olur, para güvendedir ama AC-64 düşer.
- **Elle deneme zorlaşır.** Bloke, fraud ve ödeme artık `curl` ile çağrılamaz. Tarayıcı ve genel HTTP araçları da göremez.
- **Yeni örnekler geç fark edilir.** İstemci DNS'e yalnızca bağlantı sorunlarında yeniden bakar; sonradan eklenen `account` örneği hemen yük almayabilir. Aşama 6'da örnek sayısı baştan sabittir.
- **Test değişikliği büyüktür.** Üretim kodu görece küçüktür, ama `transfer`'in bütün hata testleri WireMock'a dayanıyor.

### 19.7 Sınırlar

15. bölüme ekler:

- **Her zaman:** `.proto` dosyasını koddan önce değiştir. Her çağrıya deadline ver.
- **Önce sor:** Var olan bir alanın anlamını ya da türünü değiştirmek.
- **Asla:** İş reddini gRPC hata koduyla taşıma. `UNAVAILABLE` kodunu tek başına "işlenmedi" sayma. gRPC'nin otomatik tekrarını açma.

Kapsam dışı: müşteri API'sinin gRPC olması, streaming, TLS/mTLS, service mesh ve L7 yük dengeleyici, gRPC-Gateway, `buf` ile uyumluluk denetimi.

**`SPEC-hisse.md`'ye etkisi:** `stock` servisinin emir ve sorgu uçları baştan gRPC yazılır (gRPC portu 9582), simülatör ayarı REST kalır. Bu değişiklik bu yüzden Aşama 6'dan önce yapılmalıdır; #44, #45, #46, #48 ve #49 planlamada güncellenir. #43 (`account` üç örnek) AC-66'nın üstüne kurulur.

### 19.8 Karara bağlanan sorular

1. **`notification` Kafka'da kalır.** gRPC'ye alınsaydı 18. bölümle kazanılan bağımsızlık kaybolurdu.
2. **Hesap sorgusu ve simülatör ayarı REST kalır.** Bunları servisler değil, insan ve testler çağırır.
3. **Sıra:** önce bu değişiklik, sonra 18. bölümün kalanı (#61, #63, #64), sonra hisse alımı.

## 20. Değişiklik: GitHub Actions ile CI

Durum: onaylandı (2026-12-23), henüz uygulanmadı.

Bu bölüm davranış değiştirmez; 10. bölümdeki komutları her PR'da kendiliğinden çalıştırır.

### 20.1 Amaç

PR'ı inceleyen kişi, kodu kendi makinesinde çalıştırmadan üç soruya cevap bulur: derleniyor ve biçimi doğru mu, değişen servisin testleri geçiyor mu, coverage nasıl değişti?

### 20.2 Ne zaman ne çalışır

| İş | PR açılınca ya da güncellenince | Sürüm etiketi (`v*`) gönderilince |
|---|---|---|
| Lint | hep | hep |
| Servis testleri ve coverage | yalnızca etkilenen servisler | beşi de |
| Docker imajları | yalnızca etkilenen servisler, yalnızca derlenir | beşi de; testler geçince GHCR'a gönderilir |
| Uçtan uca testler | çalışmaz | hep |
| Coverage yorumu | en az bir servis test edildiyse | yok; sonuç sonraki PR'lar için saklanır |

İşler birbirini beklemeden paralel çalışır; her servisin testi ayrı bir makinededir. İki istisna vardır: coverage yorumu testleri, imaj gönderimi bütün testleri (uçtan uca dahil) bekler. PR'a yeni commit gelince eski çalışma iptal edilir.

`main`'e birleştirme hiçbir iş başlatmaz. Bütün işler `v` ile başlayan bir etiket gönderilince çalışır (`git tag v1.0.0 && git push origin v1.0.0`). Sürüm çalışmaları aynı anda çalışmaz; süren iptal edilmez, yenisi onu bekler.

Etikette beş servisin de test edilmesinin iki nedeni var: PR'ların karşılaştırılacağı tam bir coverage tablosu gerekir ve ayrı ayrı yeşil olan iki PR birleşince bozulabilir.

**Etkilenen servis** değişen dosyadan bulunur:

| Değişen dosya | Test | İmaj |
|---|---|---|
| `transfer/`, `account/`, `fraud/`, `fast-gateway/`, `notification/` | o servis | o servis |
| `contracts/`, kök `pom.xml`, `mvnw`, `.mvn/`, `.github/` | beşi de | beşi de |
| `Dockerfile`, `.dockerignore`, `compose.yaml` | yok | beşi de |
| `e2e-tests/`, `debezium/` | yok (lint, uçtan uca testleri derler) | yok |
| `*.md`, `tasks/`, `kafka-ui/`, `redocly.yaml`, `.gitignore` | yok | yok |
| Listede olmayan her dosya | beşi de | beşi de |

Son satır bilinçlidir: yeni bir klasör unutulursa fazla test çalışır, eksik test çalışmaz. Karşılaştırma son commit'le değil PR'ın tamamıyla yapılır; son commit yalnızca README'yi değiştirse bile PR'daki servisin testi yine çalışır.

### 20.3 İşler

- **Lint:** `./mvnw spotless:check`, artı `e2e-tests`'in derlenmesi. Uçtan uca testler PR'da çalışmadığı için en azından derlendikleri burada görülür.
- **Test:** servis başına `./mvnw -pl <servis> verify`; birim ve entegrasyon testleri birlikte. Testler Docker'ı runner'ın kendisinden kullanır.
- **Docker imajı:** `docker buildx bake`, servis tanımlarını `compose.yaml`'dan okur; Maven derlemesi bütün servisler için bir kez çalışır. PR'da imaj yalnızca derlenir. Sürüm etiketinde `ghcr.io/huseyinbabal/banking-demo/<servis>` adıyla; commit SHA'sı, sürüm (`v1.0.0`) ve `latest` etiketiyle gönderilir. Bir test düşerse hiçbir imaj gönderilmez. `latest` yalnızca en büyük sürümün çalışmasında taşınır.
- **Mimari:** Gönderilen imajlar `linux/amd64` ve `linux/arm64` içerir; GitHub makineleri amd64, geliştirici Mac'leri arm64'tür. Jar mimariden bağımsız olduğu için yalnızca son katman iki kez hazırlanır.
- **Uçtan uca:** `./mvnw -pl e2e-tests -am verify`, diğer modüllerin testleri tekrar edilmeden.
- **Sonuç (`ci`):** bütün işlerin sonucunu tek kontrolde toplar. Bir iş düşerse ya da iptal olursa kırmızıdır, gerekmediği için atlananlar sorun sayılmaz. `main`'e birleştirmek için yalnızca bu kontrol zorunludur; servis testleri her PR'da çalışmadığı için tek tek zorunlu yapılamaz.

Test düşünce surefire ve failsafe raporları indirilebilir dosya olarak eklenir.

### 20.4 Coverage

- **Araç:** JaCoCo. Birim ve entegrasyon testleri birlikte ölçülür. Yerel komutları yavaşlatmamak için yalnızca `-Pcoverage` ile açılır.
- **Ölçülen:** satır ve dal (branch). `.proto`'dan üretilen kod (`com.bank.*.v1`) sayılmaz; bizim yazmadığımız binlerce satır yüzdeyi anlamsız kılardı.
- **Ölçülmeyen:** testin ayrı süreç olarak açtığı uygulama (`CrashRecoveryIT`, `TwoInstancesIT`, `CrashIT`) ve uçtan uca testlerin konteynerleri. Buralarda çalışan kod kapsanmamış görünebilir.
- **Karşılaştırma:** en son tam çalışmanın (sürüm etiketi) coverage sonucu. Son etiketten sonra birleşen başka PR'ların etkisi de Değişim sütununda görünür; sık etiket farkı küçültür.
- **Eşik yoktur.** Düşen coverage derlemeyi kırmaz; 13. bölümdeki karar (yüzde hedefi yerine kriter başına test) geçerlidir. Tablo bilgi verir.

PR'a tek yorum yazılır, sonraki commit'lerde **aynı yorum güncellenir**:

> **Coverage** (son tam çalışma `5b78f55` ile karşılaştırma)
>
> | Servis | Satır | Değişim | Dal | Değişim |
> |---|---|---|---|---|
> | account | %97,1 | 🟢 ▲ +0,4 | %87,4 | 0,0 |
> | transfer | %95,9 | 🔴 ▼ −1,3 | %94,0 | 🔴 ▼ −0,6 |
>
> Testi çalışmayan servisler: fraud, fast-gateway, notification

(Sayılar örnektir.) Karşılaştırılacak sonuç yoksa Değişim sütunu `—` olur ve nedeni yazılır; ilk PR'da böyle olacaktır.

**Bugünkü değerler** (`feat/75` dalı, JaCoCo 0.8.16, Java 25):

| Servis | Satır | Dal |
|---|---|---|
| account | %96,7 | %87,4 |
| fast-gateway | %96,9 | %90,1 |
| fraud | %98,3 | %95,3 |
| notification | %97,2 | %82,0 |
| transfer | %97,2 | %94,6 |

Üretilen kod da sayılsaydı `.proto` kullanan dört serviste ölçülen satırların çoğu bizim yazmadığımız kod olurdu (`transfer`'de 667'ye karşı 4431 satır).

### 20.5 Güvenlik

Depo herkese açıktır, PR'ı herkes açabilir.

- İş akışı `pull_request` olayıyla çalışır. `pull_request_target` **kullanılmaz**: dışarıdan gelen kodu yazma yetkisiyle çalıştırırdı.
- Varsayılan yetki yalnızca okumadır; `pull-requests: write` yalnızca yorumu yazan işe, `packages: write` yalnızca sürüm etiketinde imaj gönderen işe verilir. GHCR'a GitHub'ın kendi geçici token'ıyla girilir.
- Fork'tan gelen PR'da GitHub yazma yetkisi vermez, yorum yazılamaz. Tablo o durumda çalışma özetinde görünür ve iş kırmızı olmaz.
- Karşılaştırma yalnızca bu depoya gönderilen sürüm etiketlerinin ürettiği sonuçla yapılır; bir PR'ın aynı adla yüklediği dosya kullanılmaz.
- Yalnızca `actions/*` ve `docker/*` action'ları kullanılır, sürümleri commit SHA'sına sabitlenir. Yorum ve tablo için dışarıdan action alınmaz. Gizli bilgi gerekmez.

### 20.6 Teknoloji ve yapı

| Parça | Sürüm |
|---|---|
| `org.jacoco:jacoco-maven-plugin` | 0.8.16 (yeni bağımlılık, yalnızca derlemede) |
| `docker/setup-buildx-action`, `setup-qemu-action`, `login-action` | v4 |
| `actions/checkout`, `setup-java`, `upload-artifact`, `download-artifact` | v7, v6, v7, v8 |
| Runner | `ubuntu-24.04`; herkese açık depoda 4 CPU, 16 GB ve ücretsiz |

```text
.github/workflows/ci.yml          bütün işler
.github/scripts/                  etkilenen servisler, coverage tablosu, imajlar; Python ve bash, ek paket yok
.github/scripts/tests/            Python betiklerinin birim testleri; lint işinde çalışır
pom.xml                           coverage profili
Dockerfile                        derleme katmanı makinenin kendi mimarisinde çalışır
```

```bash
./mvnw -Pcoverage -pl account verify              # yerelde coverage: account/target/site/jacoco/index.html
python3 -m unittest discover .github/scripts/tests
```

### 20.7 Başarı kriterleri

- **AC-69** Yalnızca `account/` değişen PR'da `account`'un testi ve imajı çalışır, diğer dördününki çalışmaz.
- **AC-70** `contracts/` ya da kök `pom.xml` değişen PR'da beş servisin testi de çalışır. Tanınmayan dosyada da böyledir.
- **AC-71** Yalnızca doküman değişen PR'da servis testi ve imaj derlemesi çalışmaz, `ci` kontrolü yeşil olur.
- **AC-72** Uçtan uca testler PR'da ve `main`'e birleşmede çalışmaz, her sürüm etiketinde çalışır.
- **AC-73** Düşen test, biçim hatası ya da derlenmeyen imaj `ci` kontrolünü kırmızı yapar.
- **AC-74** PR'da coverage tablosu tek yorumdur; ikinci commit yeni yorum açmaz, var olanı günceller.
- **AC-75** Tablodaki değişim, PR ile son tam çalışmanın değerlerinin farkıdır. Karşılaştırma yoksa sıfır değil `—` yazar.
- **AC-76** Yazma yetkisi olmayan PR'da işler çalışır, tablo çalışma özetine yazılır, `ci` yetki yüzünden kırmızı olmaz.
- **AC-77** `ci` kontrolü kırmızıyken ya da bitmemişken PR `main`'e birleştirilemez.
- **AC-78** Sürüm etiketinde bütün testler yeşilse beş servisin imajı GHCR'da o commit'in SHA'sı ve sürüm adıyla bulunur, en büyük sürümse `latest` de onu gösterir; bir test düşerse hiçbiri değişmez. PR'dan ve `main`'e birleşmeden imaj gönderilmez.
- **AC-79** Aynı imaj etiketi hem amd64 hem arm64 makinede çalışır.

**Test düzeyi:** Dosyadan servis bulma ve tablo üretme betikleri birim testiyle sınanır. AC-69, AC-71, AC-73 ve AC-74 gerçek PR'larda gözle doğrulanır; iş akışı yerelde çalıştırılamaz. AC-76 için fork gerekir, denenemezse PR'da açıkça yazılır.

### 20.8 Riskler

- **Uçtan uca hata ancak etikette görülür.** Servislerin arasını bozan bir PR yeşil görünüp `main`'i kırabilir ve bu, sonraki sürüm etiketine kadar fark edilmez; o arada birleşen PR'lar arasında nedeni aramak gerekir.
- **Maven önbelleği.** GitHub, PR'a yalnızca kendi ve hedef dalının önbelleğini verir. `main`'de iş çalışmadığı için `pom.xml` değişince her PR'ın ilk çalışması bağımlılıkları yeniden indirir.
- **İmajlar ilk gönderimde kapalıdır.** GHCR yeni paketi özel açar, deponun görünürlüğünü almaz. Herkesin çekebilmesi için depo sahibi beş paketi elle açar; açılan paket geri kapatılamaz.
- **Zamana duyarlı testler.** Bazı testler sürelere dayanıyor ve GitHub makineleri farklı hızda; ilk çalışmalarda yerelde görülmeyen düşüşler çıkabilir. Çözüm testi düzeltmektir, otomatik tekrar açılmaz.
- **İndirme sınırları.** Her iş imajları Docker Hub'dan yeniden indirir; sınıra takılırsa iş hatasız kodda da düşer ve kontrol zorunlu olduğu için birleştirmeyi bekletir.

### 20.9 Sınırlar

- **Her zaman:** Yeni servis eklenince (`stock`) 20.2'deki listeye ve test listesine ekle.
- **Önce sor:** İmajı GHCR dışında bir yere ya da PR'dan göndermek, coverage eşiği koymak, birleştirme kuralını değiştirmek, yeni bir action kullanmak.
- **Asla:** `pull_request_target` ile PR kodu çalıştırma. Düşen testi CI'da atlayarak geçirme.

Kapsam dışı: dağıtım, `compose.yaml`'ın GHCR imajlarını kullanması, eski imajların silinmesi, imaj güvenlik taraması, bağımlılık güncelleme botu, `contracts/` için Redocly denetimi.

### 20.10 Karara bağlanan sorular

1. **Lint yalnızca Spotless'tır.**
2. **Uçtan uca testler yalnızca sürüm etiketinde çalışır** (önceki karar: `main`'e her birleşmede), `e2e-tests/` ya da `debezium/` değişen PR'da da çalışmaz. PR'da yalnızca derlendikleri denetlenir.
3. **`ci` kontrolü birleştirme için zorunludur.** Kural en son, iş akışı birkaç PR'da sorunsuz çalıştıktan sonra depo ayarından açılır; önce açılsaydı `ci` işi `main`'de henüz yokken bütün PR'lar beklerdi.
4. **İmajlar GHCR'dadır.** Yalnızca sürüm etiketinden ve testler geçtikten sonra gönderilir; `latest` her zaman sınanmış bir commit'tir.
