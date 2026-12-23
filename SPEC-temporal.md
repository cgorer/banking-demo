# Spec Değişikliği: Saga'yı Temporal ile yürütmek

Durum: **uygulandı** (2026-12-23)
Ana spec: `SPEC.md`; oradaki 1-17 bu değişikliğe göre güncellendi. Bildirim adımı sonradan kalktı (`SPEC.md` 18), servisler arası REST gRPC oldu (`SPEC.md` 19); bu dosyadaki HTTP ve bildirim ifadeleri o bölümlere göre okunur.

## 1. Amaç

Saga'nın adım sırası, tekrar denemeleri, beklemeleri ve çökmeden sonra devam etmesi bizim yazdığımız işçi yerine **Temporal** ile yürütülür. Kilit, `version` kontrolü, `SKIP LOCKED` ve deneme tablosu gibi altyapı kodunu yazıp bakımını yapmayız; `transfer` içinde yalnızca havalenin kuralları kalır.

**Değişen temel karar:** Ana isterdeki "saga durumu `transfer`'in veritabanında" kararı artık geçerli değil. Saga durumu Temporal'da tutulur. `transfer` veritabanında havalenin müşteriye görünen hali kalır.

**Değişmeyenler:**

- K1-K4 kuralları, adımlar, telafi ve pivot (SPEC 1, 3.1, 3.2)
- Cevap sınıflandırması ve adım başına davranış (SPEC 4.1, 4.2, 4.3)
- `contracts/` altındaki beş sözleşme ve diğer dört servis
- Servisler arası REST. Temporal'ı yalnızca `transfer` bilir; katılımcılar Temporal worker'ı olmaz.

## 2. Değişiklikten önce

- `main`'de: `POST /transfers`, `GET /transfers/{id}`, katılımcı istemcileri ve `CallOutcome` (#9, #10). V1 migration'ında `saga` tablosu var.
- PR #31'de (#11, merge edilmedi): kendi yazdığımız saga işçisi, `saga_attempt` tablosu, mutlu yol testi.

## 3. Yeni davranış

### 3.1 Parçalar

| Parça | Görevi |
|---|---|
| `TransferWorkflow` | Adımların sırası ve kararlar. HTTP, veritabanı ya da saat kullanmaz; aynı geçmişle her zaman aynı kararı verir. |
| Activity'ler | Bütün dış işler: katılımcı çağrıları ve `transfer` tablosunu güncelleme. #10'daki istemcileri kullanır. |
| `transfer` tablosu | Havalenin içeriği ve müşterinin gördüğü durum. `GET /transfers/{id}` yalnızca burayı okur, Temporal'a sormaz. |

Workflow kimliği `transfer-{transferId}`'dir. Workflow'a yalnızca `transferId` verilir; IBAN ve tutarı activity'ler veritabanından okur. Böylece müşteri bilgisi Temporal geçmişine ve arayüzüne yazılmaz.

### 3.2 Havalenin başlatılması

Havale kaydı ile workflow iki ayrı sistemdedir, tek transaction'da yazılamaz. Sıra şöyledir:

1. `POST /transfers` havaleyi `workflow_started=false` ile yazar ve commit eder.
2. Workflow'u başlatır ve `workflow_started=true` yazar.
3. Temporal'a ulaşılamazsa ya da uygulama arada çökerse istek yine `202` alır (çökmediyse). Düzenli çalışan bir görev, başlatılmamış havaleleri birkaç saniyede bir yeniden başlatır.

Aynı havale iki kez başlatılmaya çalışılırsa Temporal ikinciyi reddeder; bu "zaten başlamış" sayılır. `Idempotency-Key` kuralları (SPEC 5.1) değişmez.

### 3.3 Adımlar ve tekrar denemeleri

| Activity | Deneme süresi | Bekleme | En fazla deneme | Tükenince |
|---|---|---|---|---|
| Fraud | 5 sn | 1, 2, 4 sn | 4 | `FAILED` |
| Bloke | 5 sn | 1, 2, 4 sn | 4 | Release → `FAILED` |
| FAST gönder | 8 sn | 2, 4, 8, 16 sn | 5; sayımı workflow yapar | Release → `FAILED` |
| FAST sonucunu öğren | 15 sn | 2 sn'den ikiye katlanır, en çok 5 dk | Sınırsız | Vazgeçilmez |
| Capture, release | 5 sn | 2 sn'den ikiye katlanır, en çok 5 dk | Sınırsız | Vazgeçilmez |
| `transfer` tablosunu güncelleme | 5 sn | 1 sn'den ikiye katlanır, en çok 1 dk | Sınırsız | Vazgeçilmez |

- **Deneme süresi**, activity'nin toplam süresidir (start-to-close) ve HTTP sürelerinden uzundur. Uygulama çökerse Temporal bunu bu süre dolunca anlar.
- İş retleri istisna değil, dönüş değeridir; tekrar denenmez. Geçici ve belirsiz hatalar istisnadır; Temporal tekrar dener.
- HTTP istemcisinin süreleri (SPEC 4.4) değişmez.

### 3.4 FAST: belirsizlik iki ayrı activity ile yönetilir

**FAST gönder** her seferinde Temporal'da **tek denemeyle** çalışır:

- `ACCEPTED` → capture.
- Sözleşmede tanımlı ret → release → `REJECTED`.
- İşlenmedi → workflow bekler ve yeniden çağırır. 5 deneme de böyle biterse release → `FAILED`.
- Beklenmeyen `4xx` → inceleme (3.6).
- **Sonuç belirsiz, activity zaman aşımına uğradı ya da çalışan uygulama çöktü** → "FAST sonucunu öğren"e geçilir ve bu adıma **bir daha dönülmez**.

**FAST sonucunu öğren** önce `GET` ile sorar. `404` ise aynı `transferId` ile yeniden gönderir. Yalnızca kesin `ACCEPTED` ya da ret ile biter; başka her durumda Temporal tekrar dener.

Böylece "belirsizlik varken release yapma" kuralı kodun yapısından gelir: belirsizlikten sonra release'e giden tek yol karşı bankanın kesin reddidir.

> FAST gönderiminde Temporal'ın kendi tekrar mekanizması **kullanılmaz**. Kullanılsaydı çökmeden sonra ödeme sorgulanmadan yeniden gönderilirdi ve önceki denemenin belirsiz olduğu bilgisi kaybolurdu.

### 3.5 Uyarı

Capture, release ve "FAST sonucunu öğren" 10. denemede de başarısız olursa `attentionRequired=true` olur ve bir kez `ERROR` loglanır. Denemeler sürer. FAST'te sayaç, sonucu öğrenme activity'sinin kendi denemelerini sayar.

### 3.6 İnceleme durumu

SPEC 4.2'de `MANUAL_REVIEW` gerektiren durumlarda `attentionRequired=true` yazılır, `ERROR` loglanır ve workflow **başarısız** olarak kapanır. Müşteri `PENDING` görmeye devam eder, bloke yerinde kalır. İnceleyen kişi havalenin bütün geçmişini Temporal arayüzünde görür; sebep giderilince workflow'u Temporal'ın `reset` komutuyla hatalı adımdan önceki noktadan sürdürebilir. Bunun için kod ya da API yazılmaz.

### 3.7 Çökme

| Ne çökerse | Ne olur |
|---|---|
| `transfer`, FAST isteği sırasında | Deneme süresi dolunca sonuç belirsiz sayılır, ilk çağrı `GET` olur |
| `transfer`, başka bir adımda | Aynı adım aynı kimlikle tekrarlanır (SPEC 5.2 bunu güvenli kılar) |
| `transfer`, kayıt ile workflow'un başlatılması arasında | Düzenli görev başlatır |
| Temporal | Yeni havaleler `202` alıp `PENDING` bekler, süren havaleler durur; dönünce ikisi de devam eder |

### 3.8 Veri modeli

Yeni migration (V2):

- `transfer` tablosuna `attention_required` ve `workflow_started` eklenir.
- `saga` tablosu silinir. `saga_attempt` hiç oluşmaz.

Ortamda korunacak havale yoktur; `saga`'daki kayıtlar taşınmaz.

## 4. Teknoloji ve ortam

- `io.temporal:temporal-spring-boot-starter` 1.42.0 (test: `temporal-testing` 1.42.0). Yalnızca `transfer` kullanır.
- Temporal sunucusu: `temporalio/temporal:1.11.0`, geliştirme sunucusu; verisi kalıcı bir Docker volume'ünde. Arayüz `8233`, bağlantı `7233` portunda.
- Bu, tek süreçli bir geliştirme sunucusudur ve kimlik doğrulaması yoktur. Canlı ortam için uygun değildir; canlıda kümeli Temporal ve kendi veritabanı gerekir (kapsam dışı).

**Denendi (2026-12-22, geçici proje, Java 25 + Spring Boot 4.1.2 + gerçek sunucu):**

| Soru | Sonuç |
|---|---|
| Starter bu sürümlerle açılıyor mu? | Evet. Temporal dokümanı 4.x desteği veriyor; SDK'nın kendi testleri 4.0.2 ile yapılıyor. |
| Tek denemeli activity zaman aşımına uğrayınca workflow bunu görüyor mu? | Evet, `TimeoutFailure` olarak |
| Aynı workflow kimliği ikinci kez başlatılabiliyor mu? | Hayır, reddediliyor |
| Beklemelere rastgelelik ekleniyor mu? | **Hayır.** 1011, 2008, 4020, 4007 ms ölçüldü; sunucu kodunda da yok |
| Testte beklemeler atlanabiliyor mu? | Evet, toplam 15 saniyelik beklemeler milisaniyeler içinde geçti |

## 5. Komutlar

```bash
docker compose up --build -d --wait          # beş servis, beş veritabanı ve Temporal
open http://localhost:8233                   # Temporal arayüzü
./mvnw -pl transfer verify                   # transfer testleri
```

Diğer komutlar değişmez.

## 6. Proje yapısı

```
transfer/src/main/java/com/bank/transfer/
  workflow/      TransferWorkflow, activity arayüzleri ve uygulamaları, tekrar ayarları, başlatma görevi
  client/        değişmez (#10)
  api/ service/ persistence/ domain/
```

`saga/` paketi olmaz.

## 7. Kod stili

```java
var sent = sendPayment(transferId);              // tek deneme; çökme ve zaman aşımı da Unknown olur
var decision = sent instanceof Unknown ? resolver.resolve(transferId) : sent;
```

- Workflow kodunda saat, rastgelelik, thread, Spring bean'i, HTTP ve veritabanı kullanılmaz; bekleme `Workflow.sleep` iledir.
- Activity dönüş tipleri `record`, `enum` ya da `sealed` tiptir; IBAN ve tutar taşımaz.

## 8. Test stratejisi

| Seviye | Nasıl |
|---|---|
| Kararlar ve beklemeler | `TestWorkflowEnvironment`: beklemeler atlanır, **gerçek süreler** test edilir. Süreleri milisaniyeye indiren test ayarı gerekmez. |
| Entegrasyon ve çökme | Gerçek PostgreSQL + gerçek Temporal (Testcontainers) + WireMock'lu katılımcılar |
| Uçtan uca | Beş gerçek servis + Temporal |

PR #31'deki `FakeParticipants` ve mutlu yol testi uyarlanarak kullanılır.

## 9. Başarı kriterleri

AC-01..AC-38 geçerliliğini korur. Değişenler:

- **AC-12** Denemeler arasındaki bekleme 3.3'teki değerlerdir (±%20 rastgelelik kalkar).
- **AC-17** "10. başarısız deneme", sonucu öğrenme activity'sinin 10. denemesidir.
- **AC-22** Capture `409` alırsa workflow başarısız kapanır; `attentionRequired=true`, `status=PENDING`, yeni deneme yok.
- **AC-26** Eş zamanlı 20 istek tek havale ve tek workflow oluşturur.
- **AC-35** Uygulama beş adımın ve release'in her birinde, activity çalışırken öldürülür; yeniden başladıktan sonraki 30 sn içinde devam eder.

Yeniler:

- **AC-39** Temporal kapalıyken `POST /transfers` 5 sn içinde `202` döner ve `GET` `PENDING` gösterir. Temporal açılınca havale müdahalesiz `COMPLETED` olur.
- **AC-40** Havale yazıldıktan sonra, workflow başlatılmadan uygulama ölürse yeniden başlayınca havale tamamlanır; tek workflow oluşur.
- **AC-41** Tamamlanan ve reddedilen havalelerin Temporal geçmişinde IBAN ve tutar geçmez.
- **AC-42** FAST gönderimi hangi sırayla başarısız olursa olsun, içinde bir belirsizlik varsa karşı bankanın kesin reddi gelmeden release çağrılmaz.
- **AC-43** Kaydedilmiş workflow geçmişleri güncel kodla yeniden oynatılabilir. Uyumsuz bir workflow değişikliği bu testi düşürür.

## 10. Sınırlar

**Her zaman**
- Dış etkisi olan her işi activity'de yap.
- Yayınlanmış workflow'un akışını değiştirirken `Workflow.getVersion` kullan.

**Önce sor**
- 3.3'teki sayıları, Temporal ya da SDK sürümünü değiştirmek

**Asla**
- FAST gönderimine Temporal'ın otomatik tekrarını açma.
- Workflow girdisine, activity sonucuna ya da hata mesajına IBAN ve tutar yazma.
- Katılımcı servisleri Temporal'a bağlama.

### Kapsam dışı

Canlıya uygun Temporal kümesi, Temporal kimlik doğrulaması ve şifreleme, operatör API'si, bitmemiş V1 saga'larının taşınması.

### Bedeli

- Çalıştırılacak yeni bir sunucu ve öğrenilecek yeni kurallar (workflow kodunun her çalışmada aynı kararı vermesi) gelir.
- Havalelerin ilerlemesi Temporal'ın ayakta olmasına bağlanır.
- Kayıt ile workflow başlatma arasına, 3.2'deki tamamlama görevi eklenir. Kendi saga'mızda ikisi tek transaction'dı.

### GitHub'daki işler

#11 Temporal'a göre yeniden yazıldı, #12-#20 güncellendi, #32 ve #33 eklendi (bkz. `tasks/plan.md`). Bu değişiklik tamamlanınca `SPEC.md`'ye işlenir (#20).

## 11. Karara bağlanan sorular

2026-12-22'de onaylananlar:

1. PR #31 merge edilmeden kapatılır. `FakeParticipants` ve mutlu yol testi #11'de uyarlanarak kullanılır.
2. V1'de Temporal'ın tek konteynerlik geliştirme sunucusu kullanılır.
3. Beklemelerdeki ±%20 rastgelelik kalkar. Aynı anda düşen havaleler aynı anda tekrar denenir.
