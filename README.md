# Prisma

Browser multi-profil untuk Android: satu aplikasi, banyak identitas. Tiap profil punya cookie, storage, dan proxy sendiri.

ID paket Android (`app.lite.container`) berasal dari sebelum aplikasi bernama Prisma dan sengaja tidak diganti: Android menganggap ID paket yang berbeda sebagai aplikasi lain, sehingga pembaruan tidak bisa terpasang di atas versi lama dan semua profil pengguna hilang. Cadangan lama (format `litecontainer-backup`) juga tetap bisa dibaca. Ikonnya adalah ikon adaptif vektor: prisma berlapis tiga (satu lapis per identitas) di atas gradasi biru, dengan lapisan monokrom untuk ikon bertema Android 13+.

## Unduh

APK resmi ada di halaman [Releases](https://github.com/BeforeCT/PRISMA/releases). Pilih `Prisma-<versi>-arm64.apk` untuk ponsel 64-bit (hampir semua ponsel sekarang), atau `Prisma-<versi>-universal.apk` kalau ragu. Butuh Android 8.0 atau lebih baru.

## Cara kerja

- **Render:** WebView sistem Android dengan API multi-profile (`androidx.webkit`). Tiap profil adalah satu profil WebView bernama `p<id>`. WebView hanya dibuat saat profil dibuka dan dihancurkan saat ditutup, jadi jumlah profil yang tersimpan tidak menambah pemakaian memori.
- **Tab:** satu profil bisa punya banyak tab yang berbagi cookie, storage, dan proxy. Tab yang tampil ditambah dua tab terakhir yang dipakai tetap hidup. Tab yang lebih lama hanya menyimpan alamatnya dan dimuat ulang saat dibuka lagi. Tautan yang meminta jendela baru dibuka sebagai tab.
- **Bookmark:** ikon bintang di bilah alamat. Bookmark bisa dibagi ke semua profil atau disimpan untuk satu profil saja. Ketuk untuk membuka, tahan untuk membuka di tab baru. Bookmark ikut cadangan, dan bookmark milik profil terhapus bersama profilnya.
- **Hapus banyak profil:** tombol centang di kanan atas daftar profil, atau tahan satu profil lalu pilih **Pilih banyak**. Ketuk profil untuk mencentangnya, atau **Pilih semua** untuk mencentang semua profil yang sedang tampil (mengikuti pencarian). **Hapus** meminta konfirmasi sekali lalu menghapus semuanya sekaligus beserta cookie, tab, dan bookmark-nya.
- **WebRTC dimatikan di profil ber-proxy:** WebRTC mengirim data langsung dari perangkat tanpa lewat proxy, sehingga situs bisa membaca IP asli. Di profil yang proxynya menyala, halaman tidak diberi WebRTC. Akibatnya panggilan video dan suara di web tidak berfungsi di profil itu. Profil tanpa proxy tidak diubah.
- **Zona waktu ikut proxy:** sakelar per profil (lembar edit dan Buat massal), mati secara bawaan. Saat profil dibuka, aplikasi menanyakan zona waktu IP keluar proxy lewat proxy itu sendiri, lalu halaman melihat jam zona tersebut (`Date` dan `Intl.DateTimeFormat`), bukan jam ponsel. Ini menghilangkan kejanggalan "IP satu negara, jam negara lain". Batasannya: web worker masih melihat jam ponsel, bahasa dan sidik jari perangkat tidak diubah, dan situs yang sengaja mencari penyamaran masih bisa menemukannya.
- **Sidik jari acak:** sakelar per profil (lembar edit dan Buat massal), mati secara bawaan. Gambar canvas, piksel WebGL, dan data audio yang dibaca situs diberi derau sangat kecil yang khas untuk profil itu: berbeda antarprofil, tetapi sama setiap kali profil dibuka dan tetap sama setelah pindah ponsel lewat cadangan. Ini cara yang dipakai Brave. Batasannya: model GPU, ukuran layar, daftar font, dan jumlah inti CPU tidak diubah; web worker tidak tercakup; dan situs bisa mengetahui bahwa ada derau, walaupun tidak bisa menghapusnya. Ini bukan penyamaran tingkat mesin browser seperti Camoufox.
- **Bingkai (iframe):** WebView tidak menjalankan skrip pelindung di bingkai kosong buatan halaman, sehingga halaman bisa membaca nilai asli dari sana. Sejak 0.10.0 pemblokir WebRTC, zona waktu, dan derau sidik jari juga diterapkan ke setiap bingkai se-asal pada saat bingkai itu dipasang.
- **Buat massal:** isi jumlah profil, daftar proxy (boleh kosong untuk profil tanpa proxy), dan halaman awal untuk semua profil. Kalau profil lebih banyak dari proxy, proxy dipakai bergiliran. Halaman awal boleh ditulis tanpa `https://`, misalnya `x.com`.
- **Unduhan:** berkas diambil oleh aplikasi sendiri lewat proxy profil dan dengan cookie profil, lalu disimpan ke `Download/Prisma`. Pengunduh bawaan Android tidak dipakai karena akan memakai IP asli perangkat. Kalau proxy profil tidak bisa dihubungi, unduhan gagal dan tidak beralih ke koneksi langsung. Tautan `blob:` (berkas yang dibuat halaman) dan `data:` juga ditangani. Daftar unduhan ada di menu ⋮.
- **Tautan dan gambar:** tahan lama untuk membuka di tab baru, menyalin, mengunduh, atau membagikan.
- **Cari di halaman**, **video layar penuh**, dan **bagikan halaman** ada di browser.
- **Tab diingat:** tab yang terbuka saat profil ditutup dibuka lagi berikutnya. Hanya tab yang tampil yang langsung dimuat.
- **Ketahanan:** kalau proses halaman WebView mati karena kehabisan memori, hanya tab yang dimuat ulang, bukan seluruh aplikasi. Kalau aplikasi sempat tertutup sendiri, pembukaan berikutnya menawarkan laporan galat untuk disalin. Laporan hanya disimpan di perangkat.
- **Mode desktop:** per tab, dari menu ⋮ di browser; tiap tab mengingat modenya sendiri. Sakelar "Tab baru dalam mode desktop" di lembar edit menentukan mode awal tab baru. Profil mengirim user agent Chrome desktop dengan versi yang sama seperti WebView perangkat, menandai dirinya bukan perangkat seluler di client hints bila WebView mendukung, dan halaman ditata selebar 1280 piksel.
- **Proxy:** `core/` adalah pustaka Rust (`libprismacore.so`). Saat profil dibuka, pustaka ini membuka proxy HTTP lokal di `127.0.0.1:<port acak>` dan WebView diarahkan ke sana. Setiap koneksi diteruskan ke proxy milik profil: HTTP, HTTPS, SOCKS4/4a, atau SOCKS5, dengan atau tanpa user dan sandi. Kalau proxy profil mati atau sandinya salah, halaman gagal dimuat (502). Koneksi tidak pernah dialihkan ke jalur langsung.
- **Sakelar proxy:** tiap profil bisa mematikan proxynya tanpa menghapus alamatnya, dari daftar profil, lembar edit, atau ikon perisai di browser. Perisai hijau berarti lewat proxy, oranye berarti proxy dimatikan dan profil memakai IP asli perangkat.
- **Daftar profil:** SQLite bawaan Android dengan `ListView` + `CursorAdapter`. Hanya baris yang terlihat yang punya view.
- **Cookie:** editor bekerja per situs, seperti ekstensi Cookie-Editor. Dibuka dari browser, ia hanya menampilkan cookie situs yang sedang dibuka (misalnya `x.com` beserta subdomainnya). Salin, simpan, dan hapus hanya mengenai situs itu. "Semua situs" menampilkan situs lain di profil. Format: JSON Cookie-Editor / EditThisCookie, `cookies.txt` Netscape, dan teks `nama=nilai; …`.
- **Cadangan otomatis:** Ekspor → Cadangan otomatis. Pilih folder (misalnya di kartu SD atau folder yang disinkronkan ke awan), jadwal (tiap hari, 3 hari, atau minggu), berapa cadangan terakhir yang disimpan (3, 7, atau 14), dan sandi. Cadangan ditulis saat tidak ada profil yang terbuka, dibaca ulang dari folder sebelum dianggap berhasil, dan hanya cadangan buatan pemasangan ini yang dihapus untuk memberi tempat. Kalau gagal lebih lama dari satu jadwal, aplikasi memberi tahu saat dibuka. Sandinya disimpan di aplikasi supaya cadangan bisa dibuat tanpa bertanya.
- **Ekspor satu profil:** tekan lama profil → "Ekspor profil ini". Hasilnya satu berkas `.lcb` (opsional bersandi) berisi proxy, cookie, bookmark, tab yang terbuka, dan sidik jari profil itu. Di ponsel tujuan, Impor menambahkannya sebagai profil baru tanpa menyentuh profil lain. Data situs selain cookie (localStorage, IndexedDB) tidak ikut; untuk itu pakai cadangan penuh.
- **Cadangan pindah perangkat:** satu file `.lcb` (ZIP, opsional dienkripsi AES-256-GCM per blok dengan kunci PBKDF2) berisi daftar profil dengan cookie, basis data aplikasi, dan berkas data WebView tiap profil: cookie, localStorage, IndexedDB. Cache tidak ikut. Saat impor:
  - **Pulihkan semuanya** mengganti seluruh data di perangkat dengan isi cadangan, sehingga sesi yang disimpan di luar cookie ikut pindah. Berkas dibongkar ke folder sementara dan baru ditukar saat aplikasi dibuka ulang, sebelum WebView menyentuh apa pun.
  - **Tambahkan sebagai profil baru** menambah profil dari cadangan tanpa menghapus yang ada. Hanya cookie yang ikut, dipasang saat tiap profil pertama dibuka.
- **Tampilan:** sistem desain bergaya Cupertino di `Ui.kt` dari View bawaan Android: mode terang dan gelap, judul besar, kartu membulat, bilah melayang tembus pandang, lembar bawah, sakelar dan ikon yang digambar dengan Canvas. Tidak ada pustaka UI, gambar, atau font tambahan.

## Format proxy yang diterima

```
socks5://user:pass@host:port      http://host:port          https://user:pass@host:port
socks4://host:port                host:port                 host:port:user:pass
user:pass@host:port               user:pass:host:port       host:port@user:pass
socks5://[2001:db8::1]:1080
```

Tanpa awalan jenis, proxy dianggap HTTP. Tombol "Tes proxy" mencoba HTTP, SOCKS5, SOCKS4, lalu HTTPS, mengisi jenis yang berhasil, dan menampilkan IP keluar.

## Build dan uji

Butuh JDK 17, Android SDK (platform 35, build-tools 35.0.0) dan NDK, Rust dengan target Android (`aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`), `cargo-ndk`, dan Gradle 8.9 atau lebih baru.

```
export ANDROID_HOME=...  ANDROID_NDK_HOME=...  GRADLE=/path/ke/gradle
sh test.sh                # uji inti Rust dan uji Robolectric; layar dirender ke app/build/shots/
NEW_KEY=1 sh build.sh     # pertama kali: membuat kunci tanda tangan sendiri, lalu APK rilis di dist/
sh build.sh               # berikutnya
```

`NEW_KEY=1` membuat `prisma.jks` dan `keystore.properties` di folder proyek. Keduanya ada di `.gitignore` dan tidak boleh di-commit. APK yang ditandatangani dengan kunci sendiri bisa dipasang di ponsel yang belum punya Prisma, tetapi tidak bisa menimpa pemasangan dari rilis resmi, karena Android menolak pembaruan yang kuncinya berbeda. Kunci rilis resmi dipegang pemilik proyek.

Setiap push dan pull request diuji dan dibangun oleh GitHub Actions (`.github/workflows/build.yml`); APK-nya bisa diunduh dari halaman run, juga dengan kunci sekali pakai.

Sebelum mengirim perubahan: `sh test.sh` harus lulus dan `gradle :app:lintRelease` tanpa galat. Aturan yang harus dijaga ada di `HANDOFF.md` (bagian "Batasan yang harus dijaga" dan "Ketahanan terhadap crash"), dan langkah uji di ponsel ada di `UJI-PONSEL.md`.

Uji Robolectric mencakup round-trip cadangan (gabung dan pulihkan penuh, dengan dan tanpa sandi, file rusak), migrasi basis data dari versi 0.1, pembacaan format cookie WebView, pemisahan cookie per situs, dan sakelar proxy. Contoh hasil render ada di `shots/`. `tools/emulator_test.sh` menjalankan uji fungsional di emulator yang sudah di-root (butuh KVM agar cukup cepat).

Pasang `dist/app-arm64-v8a-release.apk` di ponsel 64-bit, atau `app-universal-release.apk` kalau ragu.

## Batasan

- Butuh Android 8.0+ dan Android System WebView yang mendukung multi-profile (kira-kira versi 119 ke atas). Aplikasi menampilkan pesan kalau WebView terlalu lama.
- Pengaturan proxy WebView berlaku untuk seluruh proses, jadi hanya satu profil yang hidup pada satu waktu. Mengubah sakelar proxy dari dalam browser membuka ulang profil.
- Unduhan berhenti kalau profil ditutup, dan tidak bisa dilanjutkan dari tengah.
- Unduhan yang dipicu formulir POST diambil ulang dengan GET, jadi bisa gagal di situs yang mensyaratkan POST. Ini batasan WebView.
- Mode desktop mengubah user agent dan lebar tata letak. Situs masih bisa mengenali layar sentuh dan ukuran layar ponsel lewat JavaScript.
- Pulihkan penuh menyalin berkas WebView apa adanya. WebView di perangkat tujuan sebaiknya sama atau lebih baru daripada di perangkat asal; WebView yang lebih lama bisa menolak data dari versi yang lebih baru. Situs yang mengikat sesi ke perangkat atau IP tetap bisa meminta login ulang.
- Tutup semua profil sebelum mengekspor, supaya WebView sudah menulis datanya ke penyimpanan.
- Blur sungguhan hanya ada di balik lembar bawah pada Android 12+. Bilah melayang memakai lapisan tembus pandang tanpa blur.
- Pengelompokan situs memakai aturan sederhana untuk domain seperti `co.id`, bukan daftar public suffix lengkap.
- WebRTC bisa mengirim UDP di luar proxy. WebView tidak menyediakan sakelar untuk mematikannya.
- Profil yang pernah dibuka tetap dimuat oleh WebView sampai aplikasi ditutup. Setelah membuka sangat banyak profil dalam satu sesi, tutup aplikasi dari daftar aplikasi terbaru untuk melepas memorinya.
- Sidik jari perangkat (canvas, WebGL, font) sama untuk semua profil. Yang berbeda per profil hanya cookie, storage, proxy, dan user agent.

## Lisensi

[MIT](LICENSE). Siapa pun boleh memakai, mengubah, menyebarkan, dan menjual kode ini, asalkan pemberitahuan hak cipta dan teks lisensinya ikut disertakan. Tidak ada jaminan apa pun.

Kode pihak ketiga yang ikut terbangun ke dalam APK punya lisensinya sendiri: `androidx.webkit` (Apache-2.0) dan crate Rust di `core/Cargo.lock`, semuanya berlisensi permisif (kebanyakan MIT atau Apache-2.0; ada juga ISC, BSD-3-Clause, Unicode-3.0, dan CDLA-Permissive-2.0). `cargo metadata` di folder `core/` menampilkan lisensi tiap crate.
