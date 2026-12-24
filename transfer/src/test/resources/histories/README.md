# Kayıtlı havale ve hisse emri geçmişleri

Temporal, süren bir işleme (havale ya da hisse emri) devam ederken workflow kodunu baştan çalıştırır ve kodun kararlarını kayıtlı geçmişle karşılaştırır. Kod farklı bir adım isterse işlem durur. `WorkflowReplayTest` aynı karşılaştırmayı bu dosyalarla, yayından önce yapar (SPEC-temporal, AC-43).

Havaleler bu klasörde, hisse emirleri `stock-order/` altındadır; sürümleri ayrı sayılır. `HoldSaga` ikisinde de çalışır, orada yapılan değişiklik iki klasörü de ilgilendirir.

Dosya adı: `<akış sürümü>-<işlem türü>.json`. Dosyalar gerçek Temporal sunucusundan kaydedilmiştir; elle değiştirilmez.

## Test düştüyse

Akışı değiştirdiniz: adım eklediniz, sildiniz, sırasını değiştirdiniz ya da araya `Workflow.sleep` koydunuz. **Var olan dosyaları yenilemeyin**; onlar eski kodla başlamış ve hâlâ sürüyor olabilecek havaleleri temsil eder.

1. Yeni davranışı `Workflow.getVersion` arkasına alın. Eski havaleler eski yoldan, yeniler yeni yoldan gider:

   ```java
   if (Workflow.getVersion("limit-kontrolu", Workflow.DEFAULT_VERSION, 1) == 1) {
     checkLimit(transferId);
   }
   ```

2. Eski dosyalarla test yeniden geçmelidir.
3. Yeni akışı bir sonraki sürüm adıyla kaydedin ve beklenen adımlarını `WorkflowReplayTest`'e ekleyin:

   ```bash
   # Havale
   ./mvnw -pl transfer verify -Dit.test='HistoryRecorderIT#transfer*' -Dhistories.version=v3
   # Hisse emri
   ./mvnw -pl transfer verify -Dit.test='HistoryRecorderIT#order*' -Dhistories.version=v2
   ```

   Kaydedici var olan dosyanın üzerine yazmaz.

Eski sürümün dosyaları ve `getVersion` dalı, ancak o sürümle başlamış süren havale kalmadığında birlikte silinir.

## Testin yakalamadıkları

- Bekleme sürelerini ve deneme sayılarını değiştirmek testi düşürmez; süren havaleleri de durdurmaz.
- Yalnızca kayıtlı yollar korunur. 10. denemeden sonraki uyarı yolu (SPEC-temporal 3.5) ve inceleme (3.6) kayıtlı **değildir**; oralarda `getVersion` kuralına elle uyulur.
