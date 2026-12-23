<p align="center">
  <img src="docs/logo.svg" width="112" height="112" alt="Logo Prisma">
</p>

<h1 align="center">Prisma</h1>

<p align="center">
  Browser multi-profil yang ringan untuk Android.<br>
  Satu aplikasi, banyak identitas: tiap profil punya cookie, penyimpanan, dan proxy sendiri.
</p>

<p align="center">
  <a href="https://github.com/BeforeCT/PRISMA/releases"><img alt="Unduh" src="https://img.shields.io/badge/unduh-Releases-0A7BFF"></a>
  <a href="https://github.com/BeforeCT/PRISMA/actions/workflows/build.yml"><img alt="Build" src="https://github.com/BeforeCT/PRISMA/actions/workflows/build.yml/badge.svg"></a>
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84">
  <img alt="Kotlin dan Rust" src="https://img.shields.io/badge/Kotlin%20%2B%20Rust-4B3FE0">
  <a href="LICENSE"><img alt="Lisensi MIT" src="https://img.shields.io/badge/lisensi-MIT-lightgrey"></a>
</p>

<p align="center">
  <img src="shots/light-1-profiles.png" width="190" alt="Daftar profil">
  <img src="shots/dark-7-browser-chrome.png" width="190" alt="Browser dengan tab dan perisai proxy">
  <img src="shots/light-4-cookies-site.png" width="190" alt="Editor cookie per situs">
  <img src="shots/dark-11-bulk.png" width="190" alt="Buat profil massal">
</p>


## Daftar isi

- [Tentang](#tentang)
- [Fitur](#fitur)
- [Unduh dan pasang](#unduh-dan-pasang)
- [Format proxy](#format-proxy)
- [Cara kerja](#cara-kerja)
- [Membangun dari sumber](#membangun-dari-sumber)
- [Pengujian](#pengujian)
- [Batasan](#batasan)
- [Dokumen lain](#dokumen-lain)
- [Lisensi](#lisensi)

## Tentang

Prisma dibuat untuk orang yang mengelola banyak akun dari satu ponsel. Tiap profil adalah wadah terpisah: login di satu profil tidak terlihat dari profil lain, dan tiap profil bisa keluar ke internet lewat proxy yang berbeda.

Tiga hal yang dijaga sejak awal:

- **Ringan.** APK arm64 sekitar 1,7 MB. Tidak ada SDK iklan, analitik, atau pustaka UI. Satu-satunya dependensi saat berjalan adalah `androidx.webkit`.
- **Tidak bocor.** Kalau proxy sebuah profil mati, halaman gagal dimuat. Koneksi tidak pernah dialihkan diam-diam ke IP asli perangkat, termasuk untuk unduhan.
- **Tahan banyak.** Ribuan profil tersimpan tanpa menambah pemakaian memori, karena WebView hanya dibuat saat profil dibuka.

## Fitur

### Profil

- Cookie, localStorage, IndexedDB, proxy, user agent, halaman awal, dan bookmark terpisah per profil.
- **Buat massal:** isi jumlah profil, daftar proxy (boleh kosong), dan halaman awal. Kalau profil lebih banyak dari proxy, proxy dipakai bergiliran.
- **Hapus banyak sekaligus:** tombol centang di kanan atas, atau tahan satu profil lalu **Pilih banyak**. **Pilih semua** mengikuti hasil pencarian.
- **Jumlah tab dan terakhir dibuka:** di bawah tiap profil tertulis berapa tab yang ditinggalkan terbuka dan kapan profil itu terakhir dibuka, misalnya `2 tab · Dibuka 5 menit lalu`. Profil yang belum pernah dibuka menampilkan `0 tab · Belum pernah dibuka`. Profil yang paling akhir dibuka ditandai `Terakhir dibuka` dengan warna berbeda.
- **Titik tiga di kanan tiap profil** membuka menu profil (edit, cookie, grup, cek proxy, ekspor, hapus). Tekan lama tetap berfungsi.
- **Urut dan saring:** satu tombol ikon di samping kolom cari membuka satu menu. **Urutkan** menurut urutan dibuat (terlama atau terbaru dulu), terakhir dibuka, nama, tab terbanyak, atau proxy tercepat. **Tampilkan** hanya yang belum pernah dibuka, punya tab, proxy dimatikan, tanpa proxy, proxy tidak tersambung, atau proxy lambat, dan per grup. Saringan yang aktif tampil sebagai label di bawah kolom cari dan dilepas dengan sekali ketuk. Urutan diingat; saringan kembali ke "Semua" tiap aplikasi dibuka.
- **Bilah bawah:** Baru, Massal, Cek proxy, dan Pengaturan. Pengaturan berisi Ekspor cadangan, Impor cadangan, Cadangan otomatis, Penyimpanan, dan Kelola grup. Di kanan atas hanya ada tombol pilih banyak.
- **Penyimpanan:** Pengaturan > Penyimpanan menampilkan pemakaian ruang dan batas cache halaman (100 MB, 300 MB, 1 GB, atau tanpa batas; bawaan 300 MB). Kalau cache semua profil melewati batas, cache profil yang paling lama tidak dibuka dihapus saat aplikasi dibuka. Login, cookie, tab, dan data situs tidak ikut terhapus.
- **Grup berwarna:** label di samping nama profil, dengan saringan per grup. Grup ikut cadangan dan berkas satu-profil.
- **Cek proxy massal:** tombol **Cek proxy** mengecek proxy semua profil yang sedang tampil, delapan sekaligus. Hasilnya tertulis di depan proxy tiap profil: `ID · 320 ms`, `Lambat · US · 4,2 dtk` (3 detik atau lebih), atau `Tidak tersambung` dengan titik merah. Hasil dihapus begitu proxy profil itu diganti.
- **Aksi untuk banyak profil:** **Pilih banyak** → **Aksi** untuk cek proxy, atur proxy, pindahkan ke grup, atau tutup semua tab.
- **Tab baru dengan pintasan:** "Tab baru" menawarkan **Halaman awal** dan bookmark profil itu; satu ketuk membuka tab di sana. Tanpa bookmark, halaman awal langsung terbuka.
- **User agent acak:** sakelar per profil (Edit profil dan Buat massal). Situs melihat model ponsel dan versi Android lain, diundi dari 20 ponsel umum memakai angka acak profil, jadi tetap sama setiap profil dibuka dan ikut cadangan. Versi Chrome tidak diubah supaya tidak bertentangan dengan kemampuan browser yang sebenarnya. Ukuran layar, GPU, dan font tetap milik ponsel ini.
- **Hapus alamat sekali ketuk:** saat bilah alamat sedang disunting dan ada isinya, muncul tombol X di ujung kanannya yang mengosongkannya.
- **Kode 2FA per profil:** tombol kunci di bilah bawah browser menyimpan kunci 2FA (TOTP) milik profil itu dan menampilkan kodenya; ketuk untuk menyalin. Kunci disimpan terenkripsi dengan kunci Android Keystore yang tidak bisa keluar dari ponsel, terikat ke profilnya, dan tidak pernah diberikan ke halaman web. Lembarnya tidak bisa di-screenshot. Kode yang disalin ditandai sensitif dan dihapus dari papan klip setelah 60 detik bila aplikasi masih di depan. Kunci 2FA ikut cadangan hanya bila cadangan diberi sandi. **Cadangan 2FA saja:** dari lembar Kode 2FA (**Ekspor atau impor**) untuk satu profil, atau **Pengaturan** → **Ekspor kode 2FA** untuk semua profil, tanpa cookie dan data lain. Hasilnya ZIP bersandi (AES-256, format WinZip/7-Zip) berisi berkas teks dengan baris `nama|kunci`, satu berkas per profil; bisa dibuka dengan aplikasi arsip seperti ZArchiver dan sandinya, tanpa Prisma. Nama profil terlihat di daftar isi ZIP tanpa sandi; kunci dan nama kodenya tidak. Impor menerima berkas yang sama atau teks biasa berisi baris `nama|kunci`. Menu proxy profil pindah ke titik tiga; titik tiga berwarna oranye saat proxy profil dimatikan.
- **Halaman awal massal:** **Massal** → **Ubah halaman awal** memberi satu halaman awal ke semua profil yang tampil, atau ke profil yang dipilih lewat **Pilih profil sendiri**. Kosongkan untuk kembali ke halaman awal bawaan. Tab yang sudah tersimpan tidak berubah.
- **Atur proxy massal:** satu lembar untuk memasang proxy ke profil yang belum punya, mengganti proxy profil yang sudah punya, atau menghapusnya. Pilih sasaran (**Tanpa proxy**, **Ber-proxy**, **Semua**), tempel daftar, lalu **Pasang proxy**; daftar dibagikan berurutan dan dipakai bergiliran bila kurang. **Hapus proxy** meminta konfirmasi. Dibuka dari **Massal** → **Atur proxy** (berlaku untuk profil yang sedang tampil, jadi bisa dipersempit dengan pencarian, saringan, atau grup) atau dari **Pilih banyak** → **Aksi** (profil yang dicentang). Untuk menentukan sendiri profilnya dari lembar itu, ketuk **Pilih profil sendiri**, centang profil yang dimaksud, lalu **Atur proxy** di bilah bawah.
- **Duplikat beserta cookie**, dan pencarian berdasarkan nama atau proxy.

### Proxy

- HTTP, HTTPS, SOCKS4/4a, dan SOCKS5, dengan atau tanpa user dan sandi, termasuk alamat IPv6.
- **Tes proxy** mencoba tiap jenis, mengisi jenis yang berhasil, dan menampilkan IP keluar.
- **Sakelar proxy per profil** tanpa menghapus alamatnya. Perisai hijau di browser berarti lewat proxy; oranye berarti proxy dimatikan dan profil memakai IP perangkat.
- **Unduhan lewat proxy profil** dengan cookie profil, disimpan ke `Download/Prisma` atau folder lain yang dipilih. Sebelum mengunduh, nama berkas bisa diganti dan folder tujuan bisa diubah (ketuk **Simpan ke**); folder pilihan diingat untuk unduhan berikutnya. Pengunduh bawaan Android tidak dipakai karena akan memakai IP asli.

### Privasi

- **WebRTC dimatikan di profil ber-proxy.** WebRTC mengirim data langsung dari perangkat tanpa lewat proxy, sehingga situs bisa membaca IP asli. Akibatnya panggilan video dan suara di web tidak berfungsi di profil itu.
- **Zona waktu ikut IP** (sakelar per profil, bawaan mati). Halaman melihat jam di lokasi IP yang dipakai profil itu, bukan jam ponsel: IP keluar proxy, atau, di profil tanpa proxy, IP jaringan ponsel (IP VPN kalau VPN menyala). Di profil tanpa proxy lokasinya dibaca ulang setiap profil dibuka.
- **Sidik jari acak** (sakelar per profil, bawaan mati). Gambar canvas, piksel WebGL, dan data audio yang dibaca situs diberi derau sangat kecil yang khas untuk profil itu: berbeda antarprofil, sama setiap kali profil dibuka, dan ikut pindah lewat cadangan. Ini pendekatan yang dipakai Brave.
- Ketiganya juga berlaku di dalam bingkai (iframe) se-asal, tempat WebView sendiri tidak menjalankan skrip pelindung.

Batas perlindungan ini dijelaskan di bagian [Batasan](#batasan).

### Browser

- **Tab** yang berbagi cookie dan proxy profilnya. Tab yang terbuka diingat saat profil ditutup.
- **Mode desktop per tab**, dengan user agent Chrome desktop yang versinya sama seperti WebView perangkat.
- **Bookmark** yang bisa dibagi ke semua profil atau disimpan untuk satu profil saja.
- Cari di halaman, video layar penuh, bagikan halaman, dan menu tahan-lama untuk tautan dan gambar.
- Kalau proses halaman mati karena kehabisan memori, hanya tab itu yang dimuat ulang.

### Cookie

- Editor per situs, seperti ekstensi Cookie-Editor: dibuka dari browser, ia hanya menampilkan cookie situs yang sedang dibuka.
- Impor dan ekspor dalam format JSON Cookie-Editor / EditThisCookie, `cookies.txt` Netscape, dan teks `nama=nilai; …`.

### Cadangan

- **Cadangan penuh:** satu berkas `.lcb` berisi semua profil, basis data aplikasi, dan data situs tiap profil. Opsional dienkripsi dengan sandi (AES-256-GCM, kunci dari PBKDF2).
- **Cadangan otomatis:** ke folder pilihan, tiap hari, tiap 3 hari, atau tiap minggu, dengan 3, 7, atau 14 cadangan terakhir yang disimpan. Bisa dinyalakan dan dimatikan; bawaannya mati.
- **Ekspor satu profil:** satu berkas berisi proxy, cookie, bookmark, tab, dan sidik jari satu profil, untuk memindahkan satu akun ke ponsel atau orang lain.
- Saat impor, pilih **Pulihkan semuanya** (mengganti isi perangkat, sesi login ikut) atau **Tambahkan sebagai profil baru** (hanya cookie yang ikut).

### Tampilan

- Mode terang dan gelap mengikuti sistem, dengan komponen bergaya Cupertino yang digambar sendiri dari View bawaan Android.

## Unduh dan pasang

1. Buka halaman [Releases](https://github.com/BeforeCT/PRISMA/releases).
2. Unduh `Prisma-<versi>-arm64.apk`. Berkas ini cocok untuk hampir semua ponsel sekarang. Kalau ragu, pilih `Prisma-<versi>-universal.apk`.
3. Pasang. Versi baru bisa dipasang menimpa versi lama tanpa kehilangan profil.

Syarat: Android 8.0 atau lebih baru, dan Android System WebView yang mendukung multi-profil (kira-kira versi 119 ke atas). Aplikasi menampilkan pesan kalau WebView terlalu lama.

Tiap rilis menyertakan `SHA256SUMS.txt` untuk memeriksa berkas yang diunduh.

## Format proxy

```
socks5://user:pass@host:port      http://host:port          https://user:pass@host:port
socks4://host:port                host:port                 host:port:user:pass
user:pass@host:port               user:pass:host:port       host:port@user:pass
socks5://[2001:db8::1]:1080
```

Tanpa awalan jenis, proxy dianggap HTTP.

## Cara kerja

| Bagian | Isi |
| --- | --- |
| `app/` | Aplikasi Android dalam Kotlin, tanpa pustaka UI. |
| `core/` | Penerus proxy dalam Rust (`libprismacore.so`), dipanggil lewat JNI. |
| `tools/` | Uji skrip halaman, server SOCKS5 untuk uji, uji emulator, dan `mesin.sh` untuk menyiapkan mesin baru. |
| `shots/` | Hasil render layar dari uji otomatis. |
| `docs/` | Logo. |

- **Isolasi profil.** Tiap profil adalah satu profil WebView bernama `p<id>` (API multi-profil `androidx.webkit`). WebView dibuat saat profil dibuka dan dihancurkan saat ditutup.
- **Proxy.** Saat profil dibuka, inti Rust membuka proxy HTTP lokal di `127.0.0.1:<port acak>` dan WebView diarahkan ke sana. Setiap koneksi diteruskan ke proxy milik profil. Kalau proxy itu mati atau sandinya salah, halaman mendapat galat 502.
- **Skrip pelindung.** Satu skrip (`app/src/main/assets/guard.js`) disuntikkan sebelum skrip halaman. Isinya pemblokir WebRTC, zona waktu, dan derau sidik jari, dan ia memasang dirinya ke setiap bingkai se-asal.
- **Daftar profil.** SQLite bawaan Android dengan `ListView` dan `CursorAdapter`, sehingga hanya baris yang terlihat yang punya view.
- **Cadangan.** ZIP berisi `backup.json`, basis data, dan berkas data WebView tanpa cache. Pemulihan penuh dibongkar ke folder sementara dan baru ditukar saat aplikasi dibuka ulang, sebelum WebView menyentuh apa pun.

ID paket Android tetap `app.lite.container`, nama dari sebelum aplikasi ini bernama Prisma. ID itu sengaja tidak diganti: Android menganggap ID paket yang berbeda sebagai aplikasi lain, sehingga pembaruan tidak bisa terpasang di atas versi lama dan semua profil pengguna hilang. Cadangan lama (format `litecontainer-backup`) juga tetap bisa dibaca.

## Membangun dari sumber

Yang dibutuhkan: JDK 17, Android SDK (platform 35, build-tools 35.0.0) dan NDK 27.2.12479018, Gradle 8.9 atau lebih baru, Rust dengan target `aarch64-linux-android`, `armv7-linux-androideabi`, dan `x86_64-linux-android`, serta `cargo-ndk`.

Di mesin Linux yang masih kosong, satu perintah memasang semuanya ke `$HOME`:

```sh
sh tools/mesin.sh alat
. $HOME/prisma-env.sh
```

Lalu:

```sh
sh test.sh                # uji inti Rust, skrip halaman, dan Robolectric
NEW_KEY=1 sh build.sh     # pertama kali: membuat kunci tanda tangan sendiri, lalu APK rilis di dist/
sh build.sh               # berikutnya
```

`NEW_KEY=1` membuat `prisma.jks` dan `keystore.properties` di folder proyek. Keduanya ada di `.gitignore` dan tidak boleh di-commit.

APK yang ditandatangani dengan kunci sendiri bisa dipasang di ponsel yang belum punya Prisma, tetapi tidak bisa menimpa pemasangan dari rilis resmi, karena Android menolak pembaruan yang kuncinya berbeda. Kunci rilis resmi dipegang pemilik proyek.

Setiap push dan pull request diuji dan dibangun oleh GitHub Actions (`.github/workflows/build.yml`) dengan kunci sekali pakai.

## Pengujian

`sh test.sh` menjalankan tiga lapis uji di komputer, tanpa ponsel:

- **Inti Rust:** penerusan lewat SOCKS5, SOCKS4a, dan HTTP, penolakan saat sandi proxy salah, dan teks proxy yang sengaja dirusak.
- **ZIP 2FA** (`tools/zip_check.sh`): ekspor 2FA yang ditulis uji dibuka dengan 7-Zip sungguhan dan sandinya, lalu isinya dibandingkan. Dilewati bila 7-Zip tidak terpasang.
- **Skrip unduhan** (`tools/download_js_test.js`): skrip yang dipasang aplikasi ke halaman untuk unduhan dijalankan persis seperti yang dibangun kode Kotlin, terhadap halaman tiruan.
- **Skrip halaman** (`tools/guard_test.js`, `tools/tz_shim_test.js`): dijalankan di konteks V8 terpisah dengan DOM tiruan, dan aritmetika jam dibandingkan dengan jam asli di 13 zona waktu.
- **Robolectric:** layar asli aplikasi dengan WebView tiruan. Mencakup round-trip cadangan, migrasi basis data dari versi lama, format cookie, dan uji tekanan: ribuan profil, berkas cadangan yang dirusak acak, ekspor saat thread lain menulis, folder cadangan yang gagal dengan berbagai cara, dan penekanan tombol acak di setiap layar.

Yang tidak bisa dilihat uji ini: WebView yang sebenarnya, batas memori ponsel, dan perbedaan antarvendor Android. Langkah uji di ponsel ada di [`UJI-PONSEL.md`](UJI-PONSEL.md), dan apa yang sudah serta belum terbukti di ponsel dicatat di [`HANDOFF.md`](HANDOFF.md).

Sebelum mengirim perubahan, `sh test.sh` harus lulus dan `gradle :app:lintRelease` tanpa galat.

## Batasan

**Perlindungan privasi**

- Sidik jari acak hanya mengubah canvas, WebGL, dan audio. Model GPU, ukuran layar, daftar font, jumlah inti CPU, dan bahasa tidak diubah. Ini bukan penyamaran tingkat mesin browser seperti Camoufox.
- Situs bisa mengetahui bahwa ada derau, walaupun tidak bisa menghapusnya. Dengan derau, sebuah profil terlihat unik, sehingga situs yang sama bisa mengenalinya lagi di kunjungan berikutnya.
- Web worker tidak tercakup: di sana halaman masih melihat jam ponsel dan nilai asli.
- Tanpa sakelar sidik jari acak, sidik jari perangkat sama untuk semua profil.
- Mode desktop mengubah user agent dan lebar tata letak. Situs masih bisa mengenali layar sentuh dan ukuran layar ponsel lewat JavaScript.

**Aplikasi lain dan berkas dari orang lain**

- Penerus proxy tiap profil mendengarkan di alamat acak dalam ponsel (127.x.y.z) dan port acak, tanpa kata sandi. Aplikasi lain tidak bisa menemukannya dengan memindai, tetapi aplikasi yang mengetahui alamatnya dengan cara lain bisa menumpang proxy selama profil terbuka.
- "Pulihkan semuanya" menjadikan isi berkas cadangan sebagai data aplikasi. Basis datanya diperiksa lebih dulu, tetapi cookie dan data situs di dalamnya dipakai apa adanya. Pulihkan hanya cadangan buatan sendiri.
- Situs bisa mengenali Prisma dari objek unduhan yang dipasang di halaman (`PrismaDl`). Ini tidak menghubungkan satu profil dengan profil lain.
- Layar aplikasi tidak diblokir dari tangkapan layar atau perekam layar.

**Browser**

- Pengaturan proxy WebView berlaku untuk seluruh proses, jadi hanya satu profil yang hidup pada satu waktu. Mengubah sakelar proxy dari dalam browser membuka ulang profil.
- Unduhan berhenti kalau profil ditutup dan tidak bisa dilanjutkan dari tengah. Berkas yang dikirim situs sebagai jawaban formulir (POST), atau yang ditolak situs saat diminta ulang oleh aplikasi, diambil oleh halamannya sendiri lalu disimpan; berkas seperti itu dimuat ke memori dulu, jadi cocok untuk berkas kecil sampai sedang, dan formulirnya terkirim dua kali.
- Profil yang pernah dibuka tetap dimuat oleh WebView sampai aplikasi ditutup. Setelah membuka sangat banyak profil dalam satu sesi, tutup aplikasi dari daftar aplikasi terbaru untuk melepas memorinya.
- Pengelompokan situs memakai aturan sederhana untuk domain seperti `co.id`, bukan daftar public suffix lengkap.
- Blur sungguhan hanya ada di balik lembar bawah pada Android 12 ke atas.

**Cadangan**

- Pulihkan penuh menyalin berkas WebView apa adanya. WebView di perangkat tujuan sebaiknya sama atau lebih baru daripada di perangkat asal. Situs yang mengikat sesi ke perangkat atau IP tetap bisa meminta login ulang.
- Tutup semua profil sebelum mengekspor secara manual, supaya WebView sudah menulis datanya. Cadangan otomatis menunggu sendiri sampai tidak ada profil yang terbuka.
- Ekspor satu profil dan "Tambahkan sebagai profil baru" hanya membawa cookie, bukan localStorage atau IndexedDB.
- Sandi cadangan otomatis disimpan di penyimpanan pribadi aplikasi supaya cadangan bisa dibuat tanpa bertanya.

## Dokumen lain

- [`HANDOFF.md`](HANDOFF.md): keputusan desain, aturan yang harus dijaga, riwayat perubahan per versi, dan status verifikasi.
- [`UJI-PONSEL.md`](UJI-PONSEL.md): langkah uji di ponsel sungguhan.

## Lisensi

[MIT](LICENSE). Siapa pun boleh memakai, mengubah, menyebarkan, dan menjual kode ini, asalkan pemberitahuan hak cipta dan teks lisensinya ikut disertakan. Tidak ada jaminan apa pun.

Kode pihak ketiga yang ikut terbangun ke dalam APK punya lisensinya sendiri: `androidx.webkit` (Apache-2.0) dan crate Rust di `core/Cargo.lock`, semuanya berlisensi permisif (kebanyakan MIT atau Apache-2.0; ada juga ISC, BSD-3-Clause, Unicode-3.0, dan CDLA-Permissive-2.0). `cargo metadata` di folder `core/` menampilkan lisensi tiap crate.
