# Deneysel Beemio masaüstü pilotu

Bu dalda Beemio masaüstünün tek seferlik BLAKE2b-256 işlemi UniFFI üzerinden Stade Core'a gider. Beemio kimlik etiketleri, fingerprint hesaplama girdileri, veri biçimleri, el sıkışma alanları ve kalıcı anahtar kodlamaları korunur. Diğer kriptografik işlemler mevcut BouncyCastle sağlayıcısını kullanır. Android sağlayıcısı BouncyCastle kullanmaya devam eder.

Apple Silicon masaüstünde kardeş Stade Core deposunda `sh tools/build-kotlin-bindings.sh` çalıştır. Beemio Gradle'a `-PstadeCoreSdkDir=/mutlak/yol/stade-core/target` geçir. JNA aynı dizindeki `release/libstade_core_ffi.dylib` dosyasından yükler. Bu deneysel dalda eksik yerel kütüphane hata verir.

Pilot, bağımsız güvenlik denetimi ve tam ürün regresyonları bekliyor.
