# Uygulama Planı: FAST Havale Sistemi — V1

Kaynak spec: `SPEC.md` ve onu değiştiren `SPEC-temporal.md` (metinde "T"; çelişirlerse o geçerlidir). Aşama 6: `SPEC-hisse.md`. Aşama 7: `SPEC.md` 18. bölüm

Görevler GitHub Issues'da izlenir: [huseyinbabal/banking-demo](https://github.com/huseyinbabal/banking-demo/issues). Durum, kabul kriterleri ve doğrulama adımları oradadır; bu dosya yalnızca sırayı, teknik kararları ve riskleri tutar. `tasks/todo.md` yoktur.

## Yaklaşım

Önce sözleşmeler ve örnek bir servis (fraud), sonra diğer katılımcılar, sonra gerçek beş servisle mutlu yol. Hata senaryoları çalışan mutlu yolun üstüne, spec'teki gruplarla eklenir. Çökme testleri en sondadır; dayandıkları Temporal altyapısı #11 ile gelir.

## Bağımlılıklar

```mermaid
flowchart LR
    1 --> 3
    2 --> 3
    3 --> 4 --> 5 --> 12
    3 --> 6 --> 7 --> 12
    3 --> 8 --> 12
    3 --> 9 --> 10 --> 11 --> 12
    11 --> 32
    12 --> 13 --> 14 --> 15 --> 16
    16 --> 17 --> 19
    16 --> 18 --> 19
    32 --> 18
    16 --> 33 --> 20
    19 --> 20
    44 --> 45
    45 --> 46
    44 --> 47
    44 --> 48
    48 --> 49
    33 --> 49
    49 --> 50
    46 --> 51
    47 --> 51
    50 --> 51
    18 --> 51
    51 --> 52
    43 --> 52
    19 --> 52
    52 --> 53
    20 --> 53
    58 --> 59 --> 60 --> 61 --> 62 --> 63 --> 64
    64 --> 20
    61 --> 47
    62 --> 49
```

#1-#18, #32, #33, #58-#60 ve #62 tamamlandı. #19 bekletiliyor (`blocked`); yarım işi `feat/19-uctan-uca-hatalar` dalındadır.

**Sıradaki görev: #61.** Öncelik sırası: Aşama 7 (`oncelikli` etiketi, #61'den #64'e), sonra Aşama 6. #20, #19'u; #52 ve #53 de ikisini bekler.

**Paralel yapılabilir:** #11 bitince #12 ile #32; #16 bitince #17, #18 ve #33. #13-#16 aynı workflow kodunu değiştirdiği için sıralıdır. Aşama 7 sıralıdır; her görev bir öncekinin kanıtına dayanır. #43 ve #44 ondan bağımsızdır, istenirse yanında yapılabilir. #44 bitince #45 ve #48, #61 de bitince #47 paraleldir.

## Görevler

Liste yapılış sırasındadır: önce Aşama 7, sonra diğer açık görevler.

### [Aşama 7: Bildirim Kafka üzerinden](https://github.com/huseyinbabal/banking-demo/milestone/7) — öncelikli

Numarası büyük olsa da Aşama 6'dan ve bekletilen #19'dan önce yapılır. Kaynak: `SPEC.md` 18. bölüm.

1. [#58](https://github.com/huseyinbabal/banking-demo/issues/58) Transfer: havale sonucunu olay olarak outbox'a yaz
2. [#59](https://github.com/huseyinbabal/banking-demo/issues/59) Kafka ve Debezium: olay outbox'tan topic'e ulaşır (önce: #58)
3. [#60](https://github.com/huseyinbabal/banking-demo/issues/60) Notification: bildirimi Kafka'dan oluştur (önce: #59)
4. [#61](https://github.com/huseyinbabal/banking-demo/issues/61) Notification: bozuk mesaj ve veritabanı kesintisi (önce: #60)
5. [#62](https://github.com/huseyinbabal/banking-demo/issues/62) Transfer: bildirim çağrısını workflow'dan çıkar (#61'den önce yapıldı)
6. [#63](https://github.com/huseyinbabal/banking-demo/issues/63) Uçtan uca: bildirim yolundaki servisler kapalıyken havale (önce: #62)
7. [#64](https://github.com/huseyinbabal/banking-demo/issues/64) Eski bildirim ucunu ve `notificationStatus`'u kaldır (önce: #63)

Kontrol noktası 1 (#59 sonrası): bir havalenin olayı gerçek Debezium ile `transfer.events`'te görülür. Çalışmazsa sürüm kararı burada verilir, #60'a geçilmez.

Kontrol noktası 2 (#61 sonrası): bildirim iki yoldan da gelir ve teke iner; hata tablosu (18.3.4) yeşildir. REST çağrısı istek üzerine bundan önce, #60 ile birlikte kapandı (#62); #61 bitene kadar `notification-db` kesintisi ya da bozuk mesaj bir bildirimi atlatabilir.

Kontrol noktası 3 (#64 sonrası): AC-52..AC-60 yeşil, `v1-*` geçmişleri değişmeden oynatılır.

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
- [#11](https://github.com/huseyinbabal/banking-demo/issues/11) Transfer: Temporal ile mutlu yol (önce: #10)
- [#12](https://github.com/huseyinbabal/banking-demo/issues/12) Compose ortamı ve uçtan uca mutlu yol (önce: #5, #7, #8, #11)
- [#32](https://github.com/huseyinbabal/banking-demo/issues/32) Transfer: workflow başlatma güvencesi (önce: #11)

Kontrol noktası: `docker compose up --build -d --wait` sonrası elle yapılan havale COMPLETED olur ve Temporal arayüzünde görünür; AC-01 gerçek beş servisle yeşil. Hata senaryolarına geçmeden insan onayı.

### [Aşama 4: Hata senaryoları](https://github.com/huseyinbabal/banking-demo/milestone/4)

- [#13](https://github.com/huseyinbabal/banking-demo/issues/13) İş retleri ve release telafisi (önce: #12)
- [#14](https://github.com/huseyinbabal/banking-demo/issues/14) Geçici hatalarda tekrar ve vazgeçme (önce: #13)
- [#15](https://github.com/huseyinbabal/banking-demo/issues/15) Timeout: sonucu belirsiz çağrılar (önce: #14)
- [#16](https://github.com/huseyinbabal/banking-demo/issues/16) Pivottan sonrası, telafi hataları ve inceleme durumu (önce: #15)

Kontrol noktası: AC-03..AC-24 ve AC-42 yeşil; SPEC 4.2 karar tablosu ile workflow kodu birlikte gözden geçirilir. Belirsiz FAST denemesi varken release çağıran yol yoktur.

### [Aşama 5: Çökme ve tutarlılık](https://github.com/huseyinbabal/banking-demo/milestone/5)

- [#17](https://github.com/huseyinbabal/banking-demo/issues/17) Çökmeden sonra devam etme (önce: #16)
- [#18](https://github.com/huseyinbabal/banking-demo/issues/18) Birden fazla orchestrator örneği (önce: #16, #32)
- [#33](https://github.com/huseyinbabal/banking-demo/issues/33) Kayıtlı workflow geçmişleriyle uyumluluk testi (önce: #16)
- [#19](https://github.com/huseyinbabal/banking-demo/issues/19) Uçtan uca kritik hatalar (önce: #17, #18)
- [#20](https://github.com/huseyinbabal/banking-demo/issues/20) Genel tutarlılık testi, README ve spec birleştirme (önce: #19, #33, #64)

Kontrol noktası: AC-01..AC-43 (AC-24 hariç) ve AC-52..AC-60'ın her biri en az bir testle eşleşir; `./mvnw clean verify` temiz geçer; son inceleme.

### [Aşama 6: Hisse alımı](https://github.com/huseyinbabal/banking-demo/milestone/6)

- [#43](https://github.com/huseyinbabal/banking-demo/issues/43) Account: üç örnekle eş zamanlı bloke
- [#44](https://github.com/huseyinbabal/banking-demo/issues/44) Hisse alımı sözleşmeleri
- [#45](https://github.com/huseyinbabal/banking-demo/issues/45) Stock servisi: emir ve sorgulama (önce: #44)
- [#46](https://github.com/huseyinbabal/banking-demo/issues/46) Stock servisi: cevap vermeyen modlar (önce: #45)
- [#47](https://github.com/huseyinbabal/banking-demo/issues/47) Notification: hisse emri sonucu (önce: #44, #61)
- [#48](https://github.com/huseyinbabal/banking-demo/issues/48) Transfer: hisse emri başlatma ve sorgulama (önce: #44)
- [#49](https://github.com/huseyinbabal/banking-demo/issues/49) Transfer: hisse alımı mutlu yol (önce: #48, #33, #62)
- [#50](https://github.com/huseyinbabal/banking-demo/issues/50) Transfer: hisse alımında hatalar (önce: #49)
- [#51](https://github.com/huseyinbabal/banking-demo/issues/51) Compose: üçer örnek ve uçtan uca hisse alımı (önce: #46, #47, #50, #18)
- [#52](https://github.com/huseyinbabal/banking-demo/issues/52) Uçtan uca: FAST ve hisse aynı bakiyeyi paylaşır (önce: #51, #43, #19)
- [#53](https://github.com/huseyinbabal/banking-demo/issues/53) Hisse spec'ini ana spec'e işleme (önce: #52, #20)

Kontrol noktası: AC-44..AC-51 yeşil; üç orchestrator ve üç account ile aynı anda gelen 200 istekte bakiye aşılmaz.

## Teknik kararlar

Geçici bir projede Java 25 ve Spring Boot 4.1.2 ile denendi (2026-12-22):

| Karar | Gerekçe |
|---|---|
| Sözleşme testi: `com.networknt:json-schema-validator` 3.0.9 | OpenAPI 3.1 şemaları JSON Schema 2020-12'dir. Araç `contracts/*.yaml` içindeki şemayı doğrudan kullanır; `$ref`, `null` olabilen alan, desen ve fazla alan kontrolü çalıştı. Yalnızca gövdeyi doğrular; durum kodunu test ayrıca kontrol eder. |
| HTTP istemcisi: `RestClient` + JDK `HttpClient` | Bağlantı reddi (`ConnectException`), bağlantı timeout'u (`HttpConnectTimeoutException`) ve cevap timeout'u (`HttpTimeoutException`) ayrı tiplerle gelir. `HttpURLConnection` tabanlı istemci iki timeout'u aynı tiple bildirdiği için elendi. |
| `jdk.httpclient.redirects.retrylimit=1` | Bağlantı koptuğunda JDK istemcisi `GET`'i kendiliğinden ikinci kez gönderdi. Bu ayarla tek istek gitti. `PUT` ve `POST` zaten tekrarlanmadı. İlk istemciden önce ayarlanmalıdır. |
| WireMock standalone 3.13.3 | Gecikme ve bağlantı koparma Spring Boot 4.1.2 ile sorunsuz çalıştı. 4.x henüz beta. |
| Temporal: `temporal-spring-boot-starter` 1.42.0, sunucu `temporalio/temporal:1.11.0` | Java 25 ve Spring Boot 4.1.2 ile gerçek sunucuda çalıştı. Zaman aşımı workflow'a ayrı bir hata olarak ulaşıyor, aynı kimlik ikinci kez başlatılamıyor, testte beklemeler atlanabiliyor (T 4). |
| Testcontainers 2 + `postgres:18-alpine` + Flyway | Birlikte açıldı ve migration çalıştı. |

Denenmemiş tasarım kararları:

- Kararlar workflow kodundadır ve `TestWorkflowEnvironment` ile sınanır. Ayrı bir `SagaDecider` ve `saga` tablosu yoktur.
- FAST gönderimi her zaman tek denemelik activity'dir. Belirsiz sonuç ayrı bir activity'ye geçer ve geri dönmez (T 3.4).
- Hata yolları gelene kadar (#13-#16) başarılı olmayan her adım havaleyi incelemeye alır; release yapılmaz.
- `e2e-tests`, `compose.yaml`'ı değil Testcontainers'ı kullanır; geliştiricinin açık ortamıyla port çakışmaz.
- Aynı bakiyeyi paylaşan işlemler `account`'taki satır kilidiyle sıraya girer; Redis yoktur (`SPEC-hisse.md` 3).
- Uçtan uca testte her orchestrator örneği farklı bir `account` örneğine yönlendirilir. Tek ada bağlanan istemci açık bağlantıyı yeniden kullanır ve hep aynı örneğe gidebilir.
- Bildirim yolu taşınırken REST ve Kafka bir süre birlikte çalışacaktı (#60-#61); istek üzerine REST çağrısı #60 ile aynı PR'da kalktı. Sürmekte olan eski havalelerin bildirimi kaybolmaz: olayları eski bildirim adımında `outbox`'a yazılır.
- Debezium yalnızca `e2e-tests`'te açılır; `transfer` testleri `outbox` satırına, `notification` testleri gerçek Kafka'ya bakar (18.5).

## Riskler

| Risk | Etki | Önlem |
|---|---|---|
| Belirsiz bir hatanın `NOT_PROCESSED` sayılması: giden paranın blokesi kalkar | Yüksek | Sınıflandırma #10'da tek başına kanıtlanır. Tanınmayan her hata `UNKNOWN` sayılır. #15'te gönderim sonuçlarının bütün sıralamaları denenir (AC-42). |
| İstisna zincirinin sarmalanması: yukarıdaki ayar bağlantı reddini `IOException` içine koyuyor | Yüksek | Sınıflandırıcı en dıştaki nedene değil tüm zincire bakar. `HttpConnectTimeoutException`, üst tipi `HttpTimeoutException`'dan önce kontrol edilir. |
| FAST gönderiminde Temporal'ın otomatik tekrarının açık kalması: çökmeden sonra ödeme sorgulanmadan yinelenir | Yüksek | Bütün activity'lerin tekrar ayarı açıkça yazılır, varsayılana bırakılmaz (varsayılan sınırsız tekrardır). #17 çökmeden sonra ilk çağrının `GET` olduğunu kanıtlar. |
| Workflow kodunun aynı geçmişle farklı karar vermesi: süren havaleler durur | Orta | Workflow'da saat, rastgelelik, HTTP ve veritabanı yoktur. #33 kayıtlı geçmişleri yeniden oynatır. |
| Havale yazılıp workflow'un başlamaması | Yüksek | #32'nin tamamlama görevi; #32 bitene kadar bu açık bilinir. |
| Tekrar beklemeleri nedeniyle testlerin yavaşlaması | Orta | `TestWorkflowEnvironment` beklemeleri atlar; gerçek süreler sınanır. |
| Eş zamanlılık ve çökme testlerinin kararsız olması | Orta | Sabit bekleme yok; uygulama belirli çağrılarda durdurulur, sonuç Awaitility ile beklenir. |
| Uçtan uca ortamın ağırlığı (11 konteyner) | Orta | Senaryoların çoğu WireMock ile sınanır; gerçek ortamda yalnızca kritik olanlar çalışır. |
| Aynı hesaba yüklenen isteklerin `account`'un bağlantı havuzunu doldurması: işlemler reddedilmek yerine `FAILED` olur | Orta | #43 erken ölçer, #52 gerçek yükle doğrular. Düşerse havuz ya da deneme sayısı ayrıca kararlaştırılır. |
| Ortak kuralları iki workflow'a paylaştırırken süren havalelerin bozulması | Yüksek | #33, #49'den önce biter; kayıtlı geçmişler yeniden oynatılır. |
| Debezium'un PostgreSQL 18 ile çalışmaması; belge 18'i açıkça anmıyor | Giderildi | 3.8.0 ile #59'da gerçek ortamda kanıtlandı. |
| Güncelleme sırasında süren havalenin bildirimsiz kalması | Yüksek | #62 sürümü sonucun yazılmasından önce ayırır; eski yol `outbox`'a yazar (18.3.6, AC-60). |
| Debezium kapalıyken biriken WAL'ın `transfer-db` diskini doldurması | Yüksek | `max_slot_wal_keep_size=1GB` (#59). |
| Aynı dosyalarda çakışma: #59 `compose.yaml`'ı, #59 ve #63 #19'un dalındaki e2e ortamını değiştirir | Düşük | Commit edilmemiş yerel `compose.yaml` değişikliği korunur; #19'a dönülünce dal güncellenir. |

## Açık sorular

Yok.
