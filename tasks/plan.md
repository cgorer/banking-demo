# Uygulama Planı: FAST Havale Sistemi — V1

Kaynak spec: `SPEC.md`

Görevler GitHub Issues'da izlenir: [huseyinbabal/banking-demo](https://github.com/huseyinbabal/banking-demo/issues). Durum, kabul kriterleri ve doğrulama adımları oradadır; bu dosya yalnızca sırayı, teknik kararları ve riskleri tutar. `tasks/todo.md` yoktur.

## Yaklaşım

Önce sözleşmeler ve örnek bir servis (fraud), sonra diğer katılımcılar, sonra gerçek beş servisle mutlu yol. Hata senaryoları çalışan mutlu yolun üstüne, spec'teki gruplarla eklenir. Çökme testleri en sondadır ama dayandıkları kayıt modeli (#11) baştan kurulur.

## Bağımlılıklar

```mermaid
flowchart LR
    1 --> 3
    2 --> 3
    3 --> 4 --> 5 --> 12
    3 --> 6 --> 7 --> 12
    3 --> 8 --> 12
    3 --> 9 --> 10 --> 11 --> 12
    12 --> 13 --> 14 --> 15 --> 16 --> 17 --> 18 --> 19 --> 20
```

**Paralel yapılabilir:** #1 ile #2. #3 bittikten sonra dört kol: account (#4, #5), fast-gateway (#6, #7), notification (#8), transfer (#9, #10, #11). Kolların ortak dosyası yalnızca üst `pom.xml`'deki modül listesidir. #13'ten sonrası aynı karar kodunu değiştirdiği için sıralıdır.

## Görevler

### [Aşama 1: Temel](https://github.com/huseyinbabal/banking-demo/milestone/1)

- [#1](https://github.com/huseyinbabal/banking-demo/issues/1) Maven iskeleti ve ayağa kalkan fraud servisi
- [#2](https://github.com/huseyinbabal/banking-demo/issues/2) OpenAPI 3.1 sözleşmeleri
- [#3](https://github.com/huseyinbabal/banking-demo/issues/3) Fraud kontrolü (önce: #1, #2)

Kontrol noktası: `./mvnw clean verify` temiz geçer; beş sözleşme gözden geçirilip onaylanır; fraud servisi kalıbı (test düzeni, hata biçimi, sözleşme testi) diğer servislere örnek olarak onaylanır.

### [Aşama 2: Katılımcılar](https://github.com/huseyinbabal/banking-demo/milestone/2)

- [#4](https://github.com/huseyinbabal/banking-demo/issues/4) Account: bakiye blokesi (önce: #3)
- [#5](https://github.com/huseyinbabal/banking-demo/issues/5) Account: capture ve release (önce: #4)
- [#6](https://github.com/huseyinbabal/banking-demo/issues/6) Fast-gateway: ödeme ve sorgulama (önce: #3)
- [#7](https://github.com/huseyinbabal/banking-demo/issues/7) Fast-gateway: cevap vermeyen modlar (önce: #6)
- [#8](https://github.com/huseyinbabal/banking-demo/issues/8) Notification servisi (önce: #3)

Kontrol noktası: dört katılımcının testleri geçer; AC-28..AC-32 yeşil; SPEC 5.3 bloke durum tablosunun her hücresi test edilmiştir.

### [Aşama 3: Mutlu yol](https://github.com/huseyinbabal/banking-demo/milestone/3)

- [#9](https://github.com/huseyinbabal/banking-demo/issues/9) Transfer: havale başlatma ve sorgulama (önce: #3)
- [#10](https://github.com/huseyinbabal/banking-demo/issues/10) Transfer: katılımcı istemcileri ve cevap sınıflandırma (önce: #9)
- [#11](https://github.com/huseyinbabal/banking-demo/issues/11) Transfer: saga işçisi ve mutlu yol (önce: #10)
- [#12](https://github.com/huseyinbabal/banking-demo/issues/12) Compose ortamı ve uçtan uca mutlu yol (önce: #5, #7, #8, #11)

Kontrol noktası: `docker compose up --build -d --wait` sonrası elle yapılan havale COMPLETED olur; AC-01 gerçek beş servisle yeşil. Hata senaryolarına geçmeden insan onayı.

### [Aşama 4: Hata senaryoları](https://github.com/huseyinbabal/banking-demo/milestone/4)

- [#13](https://github.com/huseyinbabal/banking-demo/issues/13) İş retleri ve release telafisi (önce: #12)
- [#14](https://github.com/huseyinbabal/banking-demo/issues/14) Geçici hatalarda tekrar ve vazgeçme (önce: #13)
- [#15](https://github.com/huseyinbabal/banking-demo/issues/15) Timeout: sonucu belirsiz çağrılar (önce: #14)
- [#16](https://github.com/huseyinbabal/banking-demo/issues/16) Pivottan sonrası, telafi hataları ve inceleme durumu (önce: #15)

Kontrol noktası: AC-03..AC-24 yeşil; SPEC 4.2 karar tablosu ile kod birlikte gözden geçirilir. Belirsiz FAST denemesi varken release çağıran yol yoktur.

### [Aşama 5: Çökme ve tutarlılık](https://github.com/huseyinbabal/banking-demo/milestone/5)

- [#17](https://github.com/huseyinbabal/banking-demo/issues/17) Çökmeden sonra devam etme (önce: #16)
- [#18](https://github.com/huseyinbabal/banking-demo/issues/18) Birden fazla orchestrator örneği (önce: #17)
- [#19](https://github.com/huseyinbabal/banking-demo/issues/19) Uçtan uca kritik hatalar (önce: #18)
- [#20](https://github.com/huseyinbabal/banking-demo/issues/20) Genel tutarlılık testi ve README (önce: #19)

Kontrol noktası: 38 başarı kriterinin her biri en az bir testle eşleşir; `./mvnw clean verify` temiz geçer; son inceleme.

## Teknik kararlar

Geçici bir projede Java 25 ve Spring Boot 4.1.2 ile denendi (2026-12-22):

| Karar | Gerekçe |
|---|---|
| Sözleşme testi: `com.networknt:json-schema-validator` 3.0.9 | OpenAPI 3.1 şemaları JSON Schema 2020-12'dir. Araç `contracts/*.yaml` içindeki şemayı doğrudan kullanır; `$ref`, `null` olabilen alan, desen ve fazla alan kontrolü çalıştı. Yalnızca gövdeyi doğrular; durum kodunu test ayrıca kontrol eder. |
| HTTP istemcisi: `RestClient` + JDK `HttpClient` | Bağlantı reddi (`ConnectException`), bağlantı timeout'u (`HttpConnectTimeoutException`) ve cevap timeout'u (`HttpTimeoutException`) ayrı tiplerle gelir. `HttpURLConnection` tabanlı istemci iki timeout'u aynı tiple bildirdiği için elendi. |
| `jdk.httpclient.redirects.retrylimit=1` | Bağlantı koptuğunda JDK istemcisi `GET`'i kendiliğinden ikinci kez gönderdi. Bu ayarla tek istek gitti. `PUT` ve `POST` zaten tekrarlanmadı. İlk istemciden önce ayarlanmalıdır. |
| WireMock standalone 3.13.3 | Gecikme ve bağlantı koparma Spring Boot 4.1.2 ile sorunsuz çalıştı. 4.x henüz beta. |
| Testcontainers 2 + `postgres:18-alpine` + Flyway | Birlikte açıldı ve migration çalıştı. |

Denenmemiş tasarım kararları:

- Saga kararları tek saf sınıfta (`SagaDecider`) toplanır: girdi adım, sonuç ve deneme geçmişi; çıktı sonraki durum. SPEC 4.2 tablosu bu sınıfın birim testidir.
- `STARTED` deneme kaydı, kilit ve `version` alanı ilk işçiyle (#11) gelir. Sonradan eklemek işçiyi yeniden yazdırırdı.
- `e2e-tests`, `compose.yaml`'ı değil Testcontainers'ı kullanır; geliştiricinin açık ortamıyla port çakışmaz.

## Riskler

| Risk | Etki | Önlem |
|---|---|---|
| Belirsiz bir hatanın `NOT_PROCESSED` sayılması: giden paranın blokesi kalkar | Yüksek | Sınıflandırma #10'da tek başına kanıtlanır. Tanınmayan her hata `UNKNOWN` sayılır. #15'te hiçbir belirsiz geçmişin release üretmediği test edilir. |
| İstisna zincirinin sarmalanması: yukarıdaki ayar bağlantı reddini `IOException` içine koyuyor | Yüksek | Sınıflandırıcı en dıştaki nedene değil tüm zincire bakar. `HttpConnectTimeoutException`, üst tipi `HttpTimeoutException`'dan önce kontrol edilir. |
| Tekrar deneme sayaçları nedeniyle testlerin yavaşlaması | Orta | Süreler ayardan milisaniyeye indirilir. Gerçek değerler yalnızca birim testinde kontrol edilir. |
| Eş zamanlılık ve çökme testlerinin kararsız olması | Orta | Sabit bekleme yok; işçi belirli noktalarda durdurulur, sonuç Awaitility ile beklenir. |
| Uçtan uca ortamın ağırlığı (10 konteyner) | Orta | Senaryoların çoğu WireMock ile sınanır; gerçek ortamda yalnızca kritik olanlar çalışır. |

## Açık sorular

Yok.
