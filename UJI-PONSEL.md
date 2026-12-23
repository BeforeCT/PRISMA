# Uji Prisma di ponsel

Semua uji otomatis berjalan di komputer dengan WebView tiruan. Daftar ini berisi hal yang hanya bisa dibuktikan di ponsel. Kira-kira 30 menit. Catat merek ponsel, versi Android, dan versi "Android System WebView" (Setelan > Aplikasi).

Kalau aplikasi tertutup sendiri di langkah mana pun: buka lagi, ketuk **Salin laporan** pada lembar "Aplikasi sempat tertutup sendiri", dan simpan teksnya bersama nomor langkahnya. Kalau lembar itu tidak muncul, crash-nya terjadi di luar kode Kotlin (inti proxy atau WebView); catat langkahnya saja.

Untuk log lengkap lewat kabel USB: `adb logcat -b crash -b main -d > log.txt` segera setelah kejadian. Pesan "ANR in app.lite.container" berarti aplikasi macet, bukan crash.

## 1. Pasang dan buka

1. Pasang APK menimpa versi lama. Profil lama harus masih ada.
2. Buka satu profil dengan proxy, kunjungi `https://api.ipify.org`. IP yang tampil harus IP proxy.
3. Matikan proxy lewat menu, muat ulang. IP berubah ke IP asli. Nyalakan lagi.
4. Dengan proxy menyala, buka `https://browserleaks.com/webrtc`. Halaman harus menyatakan WebRTC tidak tersedia dan tidak menampilkan IP asli perangkat. Kalau IP asli muncul, laporkan beserta versi WebView.
5. Tahan sebuah tautan, pilih **Buka di tab baru**. Tab baru memuat halaman itu.
6. Edit profil ber-proxy, nyalakan **Zona waktu ikut IP**, simpan, buka profilnya, kunjungi `https://browserleaks.com/javascript` atau `https://whoer.net`. Zona waktu yang tampil harus zona negara proxy, dan jam lokal di halaman harus jam di sana. Catat berapa detik profil itu terbuka pertama kali.
7. Di profil yang sama buka beberapa situs yang biasa dipakai (login, kalender, obrolan). Catat kalau ada halaman yang rusak atau jamnya aneh; matikan sakelarnya dan bandingkan.
8. Masih di `https://browserleaks.com/javascript`, ketuk tombol **iframe.contentWindow** di bagian atas. System Time harus tetap zona proxy. Di 0.9.0 langkah ini menampilkan `GMT+0700`.
9. Buat dua profil dengan **Sidik jari acak** menyala dan satu profil dengan sakelar mati. Di ketiganya buka `https://browserleaks.com/canvas` dan catat nilai "Signature" (hash). Yang diharapkan: ketiga nilai berbeda; menutup lalu membuka lagi profil yang sama memberi nilai yang sama. Ulangi di `https://browserleaks.com/webgl` (bagian hash gambar) dan `https://audiofingerprint.openwpm.com`.
   Sudah terlihat di ponsel pemilik pada 0.10.0: dengan sakelar mati Signature sama dengan ribuan pengguna lain, dengan sakelar menyala Signature unik. Yang belum dicek: dua profil menyala saling berbeda, dan profil yang sama tetap sama setelah dibuka lagi.
10. Di profil dengan sidik jari acak, buka situs yang memakai canvas sungguhan (peta, editor gambar, gim ringan, pemindai QR). Catat kalau ada yang tampil rusak atau lambat.

## 2. Buat massal

1. **Massal** > jumlah 1000, tanpa proxy, halaman awal `x.com` > **Buat profil**. Catat berapa detik sampai selesai.
2. Gulir daftar dari atas ke bawah dengan cepat. Tidak boleh tersendat lama.
3. Cari "Profil 999". Hasil muncul segera.
4. Buka Profil 999. Halaman awalnya x.com.
5. Ulangi dengan 1000 profil dan 5 baris proxy. Buka dua profil berbeda, cek IP masing-masing.

6. Ketuk tombol centang di kanan atas, cari "Profil 99", **Pilih semua**, **Hapus**. Hanya profil yang tampil di pencarian yang terhapus. Catat berapa detik.
7. Buka tiga profil sebentar lalu tutup. **Pilih semua** tanpa pencarian, **Hapus**. Daftar kosong, aplikasi tidak macet. Tutup dan buka lagi aplikasinya; tidak boleh crash.

8. Buka dua tab di satu profil. Di tab pertama pilih **Mode desktop** dari menu ⋮. Pindah ke tab kedua: tampilannya tetap seluler dan menunya menawarkan "Mode desktop", bukan "Kembali ke tampilan seluler". Tutup dan buka lagi profilnya: tiap tab kembali dengan modenya sendiri.

9. Buat 5 profil, hapus semuanya, lalu buat dua profil satu per satu dan beberapa lewat Massal. Nomornya harus mulai lagi dari 1 dan berurutan (1, 2, lalu 3 dan seterusnya), bukan melompat.

10. **Jumlah tab dan terakhir dibuka.** Buat profil baru: di bawahnya harus tertulis `0 tab · Belum pernah dibuka`. Buka profil itu, buka dua tab (misalnya Google dan Facebook), lalu keluar. Yang diharapkan: `2 tab · Terakhir dibuka baru saja` berwarna biru. Buka profil lain sebentar lalu keluar: penanda `Terakhir dibuka` pindah ke profil itu, dan profil pertama menjadi `2 tab · Dibuka … menit lalu`. Tutup satu tab di profil pertama lalu keluar: angkanya menjadi 1.

11. **Titik tiga.** Ketuk titik tiga di kanan sebuah profil: menu profil harus terbuka tanpa tekan lama, dan mengetuk bagian lain baris tetap membuka profil.
12. **Urut dan saring.** Di samping kolom cari ada satu ikon (tiga garis). Ketuk → "Terakhir dibuka": profil yang baru dibuka harus di paling atas. Ketuk lagi → "Belum pernah dibuka": hanya profil itu yang tersisa, dan label "Belum pernah dibuka ×" muncul di bawah kolom cari; ketuk labelnya untuk melepas saringan. Menunya panjang: periksa bahwa ia bisa digulir sampai "Kelola grup…", tidak terpotong di tepi layar dan tertutup saat diketuk di luarnya. Tutup dan buka lagi aplikasinya: urutan tetap, saringan kembali ke "Semua".
13. **Grup.** Titik tiga → "Pindahkan ke grup" → "Grup baru…", beri nama dan warna. Label grup harus muncul di samping nama. Ketuk "Grup" lalu pilih grup itu: hanya anggotanya yang tampil. Periksa apakah label, sakelar, dan titik tiga muat di layar tanpa saling menimpa.
14. **Cek proxy massal.** Ketuk "Cek proxy" → "Mulai cek". Hitungan harus berjalan, dan setelah selesai tiap profil menampilkan negara dan waktu (misalnya `ID · 320 ms`) atau `Tidak tersambung` dengan titik merah. Bandingkan dua atau tiga hasil dengan "Tes proxy" di Edit. Coba juga "Berhenti" di tengah jalan.
15. **Ganti proxy dan tutup tab massal.** Centang (kanan atas) → pilih beberapa profil → "Aksi" → "Atur proxy" → "Ber-proxy", tempel daftar baru, "Pasang proxy". Proxy tiap profil harus berganti sesuai urutan dan login tidak hilang. Lalu "Aksi" → "Tutup semua tab": jumlah tab profil terpilih menjadi 0.

## 3. Memori dan proses WebView

1. Di satu profil buka 15 tab situs berat (YouTube, X, Facebook, peta). Berpindah antar tab.
2. Tekan Home, buka 3 aplikasi berat lain, kembali ke Prisma. Yang diharapkan: tab dimuat ulang, aplikasi tidak tertutup.
3. Kalau muncul pesan bahwa halaman dimuat ulang karena memori, itu perilaku yang benar. Catat seberapa sering.
4. Dengan adb: `adb shell dumpsys meminfo app.lite.container` saat 15 tab terbuka. Catat baris TOTAL.

## 4. Macet saat menutup profil (ANR)

Ini satu-satunya dugaan macet yang belum terukur: saat profil dijeda, cookie dari setiap host yang pernah dimuat dibaca ulang. Sejak 0.7.3 pekerjaan itu dipotong-potong, baik saat menutup profil maupun saat membuka layar cookie, tetapi lamanya satu pembacaan di WebView asli belum pernah diukur.

1. Pakai satu profil untuk menjelajah 30 situs berita dan belanja yang penuh iklan (tiap situs menambah puluhan host).
2. Tekan Home. Aplikasi harus langsung hilang tanpa jeda.
3. Buka lagi, ketuk tombol cookie. Layar harus langsung terbuka; kalau cookie-nya banyak, tulisan "Memuat cookie…" tampil dulu. Catat berapa detik sampai daftarnya terisi.
4. Ulangi langkah 2 sepuluh kali berturut-turut dengan cepat.
5. Tutup profil itu, lalu segera tekan lama barisnya > **Duplikat beserta cookie**. Salinan boleh muncul sesaat kemudian, tetapi layar tidak boleh macet. Buka salinannya: akun yang tadi login harus masih login.
6. Tutup profil itu lagi, lalu segera mulai ekspor cadangan. Lembar "Mengekspor" harus langsung tampil.

## 5. Unduhan

1. Unduh berkas 50 MB lewat profil ber-proxy. Berkas muncul di folder Download dan ukurannya benar.
2. Matikan data seluler di tengah unduhan. Unduhan harus gagal dengan pesan, bukan crash.
3. Unduh gambar lewat tekan lama, dan satu berkas dari situs yang memakai tautan `blob:` (misalnya ekspor dari aplikasi web).

## 6. Cadangan

1. Ekspor dengan sandi saat ada 2000 profil. Catat lamanya dan ukuran berkas.
2. Hapus data aplikasi, pulihkan penuh dari berkas tadi. Aplikasi menutup dan membuka ulang; semua profil kembali dan satu akun yang tadinya login masih login.
3. Coba pulihkan berkas yang bukan cadangan (foto apa saja). Harus ditolak dengan pesan.
4. **Ekspor satu profil.** Tekan lama satu profil yang sudah login → "Ekspor profil ini" → beri sandi → simpan. Kirim berkasnya ke ponsel lain (atau hapus profilnya), lalu Impor. Yang diharapkan: satu profil baru dengan nama, proxy, dan tab yang sama, dan akunnya masih login setelah dibuka. Profil lain tidak berubah.
5. **Cadangan otomatis, sekarang juga.** Pengaturan → Cadangan otomatis → Pilih folder (buat folder baru, misalnya `Download/Prisma`) → nyalakan → Simpan. Buka lagi lembarnya → "Cadangkan sekarang". Yang diharapkan: pesan "Cadangan tersimpan" dan satu berkas `prisma-otomatis-TANGGAL-JAM.lcb` di folder itu. Catat kalau pemilih folder menolak folder tertentu.
6. **Cadangan otomatis, terjadwal.** Biarkan jadwal "Tiap hari" menyala. Besoknya periksa folder: harus ada berkas baru tanpa Anda melakukan apa pun selain memakai ponsel seperti biasa. Kalau tidak ada, buka Prisma sekali dan periksa lagi beberapa detik kemudian; catat mana yang terjadi. Ini menunjukkan apakah ponsel Anda menjalankan job latar belakang.
7. Pulihkan penuh dari salah satu berkas `prisma-otomatis-…` (langkah 2 dengan berkas itu).

## 7. Gangguan

1. Putar layar saat lembar Massal terbuka, saat halaman dimuat, dan saat video layar penuh.
2. Ketuk satu profil dua kali dengan cepat. Hanya satu jendela profil yang terbuka.
3. Saat ekspor berjalan, tekan Home lalu kembali.
4. Perbarui "Android System WebView" dari Play Store saat satu profil terbuka, lalu kembali ke Prisma.
5. Setelan > Opsi pengembang > "Jangan simpan aktivitas" dinyalakan, lalu ulangi bagian 1 dan 3.
6. Mode hemat baterai menyala, biarkan profil di latar 10 menit, kembali.
7. Dengan "Jangan simpan aktivitas" menyala: **Ekspor** dengan sandi, pilih lokasi, lalu impor berkasnya. Berkas harus meminta sandi (artinya terenkripsi).
8. Di layar cookie semua situs pada profil yang sudah lama dipakai, ketuk **Salin**. Hasilnya tersalin atau muncul pesan "Terlalu besar untuk disalin"; aplikasi tidak boleh tertutup.

## 8. Yang baru di 0.14.0

1. **Masih bisa browsing lewat proxy.** Ini yang terpenting: penerus proxy pindah ke alamat acak dan aturan proxy WebView berubah. Buka profil ber-proxy, kunjungi `https://api.ipify.org` dan satu situs `http://` biasa. IP harus IP proxy. Unduh satu berkas lewat profil itu.
2. **Tutup profil tidak membocorkan IP.** Buka profil ber-proxy di situs yang ramai (media sosial), ketuk Tutup, lalu langsung buka profil tanpa proxy. Tidak boleh ada pesan galat, dan profil kedua harus terbuka normal. Lalu buka lagi profil ber-proxy dalam 1 detik setelah menutup profil lain: IP tetap IP proxy.
3. **VPN.** Nyalakan VPN. Buat profil tanpa proxy, nyalakan **Zona waktu ikut IP**, buka, kunjungi `https://browserleaks.com/javascript`. Zona waktu harus zona negara server VPN. Catat berapa detik sampai halaman pertama muncul. Ganti server VPN ke negara lain, tutup dan buka lagi profilnya: zona ikut berganti.
4. **Penyimpanan.** Pengaturan → Penyimpanan. Catat angka "Cache halaman" dan "Total". Pilih batas 100 MB, tutup aplikasi dari daftar aplikasi terbaru, buka lagi, lihat angkanya turun. Buka satu profil yang sudah login: harus masih login.
5. **Bersihkan cache sekarang.** Ketuk, setujui. Aplikasi membuka ulang, cache mendekati 0, semua login masih ada.
6. **Impor berkas titipan.** Kalau punya berkas profil dari orang lain yang proxy-nya tertulis `direct` atau `none`: setelah diimpor profilnya harus tampil "Tanpa proxy", bukan berperisai hijau.
7. **Unduhan blob.** Di situs yang mengekspor berkas lewat tautan `blob:`, nama di lembar "Unduh berkas?" harus sama dengan nama berkas yang tersimpan.
8. **Cadangan lama.** Impor satu cadangan bersandi buatan versi sebelum 0.14.0. Harus tetap terbaca.
9. **Salin cookie** di Android 13 ke atas: pratinjau papan klip tidak menampilkan isi cookie.

10. **Bilah bawah (0.14.1).** Bilah bawah berisi empat tombol: Baru, Massal, Cek proxy, Pengaturan. Tidak ada yang terpotong, dan ikon roda gigi terlihat jelas di mode terang dan gelap. Pengaturan membuka lembar berisi Ekspor cadangan, Impor cadangan, Cadangan otomatis, Penyimpanan, dan Kelola grup; coba tiap barisnya sekali. Di kanan atas hanya ada tombol centang (pilih banyak).

11. **Unduhan yang ditolak situs (0.14.2).** Di GitHub: Settings → Password and authentication → Recovery codes → View → Download. Yang diharapkan: `github-recovery-codes.txt` tersimpan dan isinya kode yang sama dengan di layar. Di 0.14.1 langkah ini gagal dengan "server menjawab 404". Kalau masih gagal, catat pesan galatnya persis. Coba juga satu unduhan biasa (gambar atau PDF) untuk memastikan jalur lama tidak terganggu.

12. **Atur proxy massal (0.15.0).** Siapkan beberapa profil tanpa proxy dan beberapa ber-proxy. "Massal" → "Atur proxy": keterangan di bawah kotak harus menyebut jumlah profil tanpa proxy yang benar. Tempel 2 proxy, "Pasang proxy": hanya profil tanpa proxy yang terisi, bergiliran; profil lain tidak berubah. Ulangi dengan "Ber-proxy" (ganti) dan cek satu profil benar-benar keluar lewat proxy barunya. Terakhir "Hapus proxy": harus ada pertanyaan dulu, lalu profil itu tampil tanpa proxy dan membuka situs dengan IP ponsel. Coba juga dengan pencarian atau grup aktif: hanya profil yang tampil yang boleh berubah. Nilai apakah lembarnya nyaman di layar ponsel saat papan ketik muncul.

13. **Pilih profil sendiri untuk proxy (0.15.1).** "Massal" → "Atur proxy" → "Pilih profil sendiri". Bilah bawah harus berisi Pilih semua, Atur proxy, Batal. Centang tiga profil, "Atur proxy": judul lembar "Atur proxy 3 profil". Pasang, ganti, lalu hapus proxy; hanya tiga profil itu yang boleh berubah. Tombol kembali ponsel saat memilih harus keluar dari mode pilih.

14. **Nama dan folder unduhan (0.16.0).** Unduh satu berkas. Di lembar "Unduh berkas?" ganti namanya, lalu "Unduh": berkas harus tersimpan dengan nama itu di `Download/Prisma`. Unduh lagi, ketuk "Simpan ke" → "Pilih folder lain", pilih folder (misalnya `Documents`), lalu "Unduh": berkas harus muncul di folder itu, dan dari lembar Unduhan harus bisa dibuka. Unduhan berikutnya harus langsung menawarkan folder yang sama. Coba juga nama tanpa ekstensi (ekstensi asli harus tetap ada), unduhan blob (misalnya ekspor dari sebuah situs), dan "Kembali ke Download/Prisma". Laporkan kalau nama berkas di folder pilihan mendapat ekstensi ganda.
15. **Halaman awal massal (0.16.0).** "Massal" → "Ubah halaman awal", isi `google.com`, "Terapkan". Buka profil yang belum punya tab: harus membuka alamat itu. Profil yang punya tab tersimpan tetap membuka tabnya. Ulangi dengan "Pilih profil sendiri".

16. **Kode 2FA (0.17.0). Cadangkan dulu sebelum memasang versi ini.** Buka sebuah profil: di bilah bawah ada ikon kunci, perisai proxy sudah tidak ada, dan menu titik tiga berisi "Proxy: …". Ketuk ikon kunci → "Tambah kode 2FA", isi nama dan kunci dari situs (pakai akun uji dulu, jangan akun utama). Kodenya harus sama dengan yang dibuat aplikasi autentikator lain untuk kunci yang sama, dan harus diterima situsnya. Ketuk baris: kode tersalin; tempel di kolom kode situs. Coba screenshot lembar itu: harus ditolak atau hitam. Buka profil lain: kodenya tidak boleh terlihat. Tutup aplikasi sepenuhnya, buka lagi: kode masih ada. Matikan proxy sebuah profil ber-proxy: titik tiga harus oranye.
17. **Cadangan 2FA (0.17.0).** Ekspor cadangan **dengan sandi**, lalu di ponsel lain (atau setelah hapus data aplikasi) impor: kode 2FA harus ada dan menghasilkan kode yang sama. Ekspor **tanpa sandi** dan impor di ponsel lain: profil ada, kode 2FA tidak ada (atau tampil "Tidak bisa dibuka di perangkat ini" setelah pulihkan penuh).

18. **Ekspor 2FA saja (0.17.0).** Pengaturan → "Ekspor kode 2FA", beri sandi, simpan. Buka berkas `prisma-2fa.zip` dengan ZArchiver: harus meminta sandi, lalu menampilkan satu berkas teks per profil berisi baris `nama|kunci`. Masukkan salah satu kunci itu ke aplikasi autentikator lain: kodenya harus sama dengan yang di Prisma. Ulangi dari dalam profil: Kode 2FA → "Ekspor atau impor" → "Ekspor ke berkas", lalu di profil lain "Impor dari berkas" dengan berkas itu.

19. **Tombol X bilah alamat (0.17.0).** Ketuk bilah alamat di dalam profil: di ujung kanannya muncul X. Ketuk X: alamat kosong, papan ketik tetap terbuka. X hilang saat bilah kosong atau tidak sedang disunting.

20. **Tab baru (0.18.0).** Simpan dua bookmark di sebuah profil. Titik tiga → "Tab baru": muncul "Halaman awal" dan kedua bookmark; ketuk salah satu, tab baru terbuka di alamat itu. Ulangi lewat tombol tab → "Tab baru". Di profil tanpa bookmark, "Tab baru" langsung membuka halaman awal.
21. **User agent acak (0.18.0).** Edit profil → nyalakan "User agent acak" → buka profil → kunjungi situs penampil user agent (misalnya whatismybrowser.com): model ponsel bukan model ponsel ini, versi Chrome tetap. Tutup dan buka lagi: sama. Profil lain dengan sakelar yang sama: model berbeda (bisa kebetulan sama, ada 20 pilihan). Coba masuk ke satu situs yang biasa dipakai untuk memastikan tidak ditolak.

## Yang perlu dilaporkan

Nomor langkah yang gagal, apa yang terlihat, laporan crash kalau ada, dan angka dari langkah 2.1, 3.4, 4.3, dan 6.1.
