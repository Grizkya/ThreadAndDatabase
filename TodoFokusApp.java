import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class TodoFokusApp extends JFrame {

    // ====================== KONFIGURASI DATABASE ======================
    private static final String DB_URL = "jdbc:mysql://localhost:3306/toDo?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    private static final String DB_USER = "root";
    private static final String DB_PASS = "";

    // ====================== MODEL ======================
    enum Status { PENDING, RUNNING, PAUSED, DONE }

    static class Tugas {
        final int id;
        String judul;
        int durasiDetik;
        int sisaDetik;
        Status status;
        int jumlahSesi;

        Tugas(int id, String judul, int durasiDetik, int sisaDetik, Status status, int jumlahSesi) {
            this.id = id;
            this.judul = judul;
            this.durasiDetik = durasiDetik;
            this.sisaDetik = sisaDetik;
            this.status = status;
            this.jumlahSesi = jumlahSesi;
        }
    }

    // ====================== (DAO) Data Access Object ======================
    static class TugasDao {
        private Connection open() throws SQLException {
            return DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
        }

        List<Tugas> findAll() throws SQLException {
            String sql = "SELECT id, judul, durasi_detik, sisa_detik, status, jumlah_sesi FROM tugas ORDER BY id";
            List<Tugas> list = new ArrayList<>();
            try (Connection c = open();
                 PreparedStatement ps = c.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Tugas( rs.getInt("id"), rs.getString("judul"), rs.getInt("durasi_detik"), rs.getInt("sisa_detik"), Status.valueOf(rs.getString("status")), rs.getInt("jumlah_sesi")));
                }
            }
            return list;
        }

        int insert(String judul, int durasiDetik) throws SQLException {
            String sql = "INSERT INTO tugas (judul, durasi_detik, sisa_detik) VALUES (?, ?, ?)";
            try (Connection c = open();
                 PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, judul);
                ps.setInt(2, durasiDetik);
                ps.setInt(3, durasiDetik);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) return keys.getInt(1);
                }
            }
            throw new SQLException("Gagal mengambil ID tugas baru.");
        }

        void updateProgress(int id, int sisaDetik, Status status, int jumlahSesi) throws SQLException {
            String sql = "UPDATE tugas SET sisa_detik = ?, status = ?, jumlah_sesi = ? WHERE id = ?";
            try (Connection c = open(); PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setInt(1, sisaDetik);
                ps.setString(2, status.name());
                ps.setInt(3, jumlahSesi);
                ps.setInt(4, id);
                ps.executeUpdate();
            }
        }

        void delete(int id) throws SQLException {
            try (Connection c = open();
                 PreparedStatement ps = c.prepareStatement("DELETE FROM tugas WHERE id = ?")) {
                ps.setInt(1, id);
                ps.executeUpdate();
            }
        }

        /** Jika aplikasi sempat mati mendadak, status RUNNING dipulihkan menjadi PAUSED. */
        void pulihkanStatusRunning() throws SQLException {
            try (Connection c = open();
                 PreparedStatement ps = c.prepareStatement(
                         "UPDATE tugas SET status = 'PAUSED' WHERE status = 'RUNNING'")) {
                ps.executeUpdate();
            }
        }
    }

    // ====================== TABLE MODEL ======================
    static class TugasTableModel extends AbstractTableModel {
        private final String[] cols = {"ID", "Judul", "Durasi", "Sisa", "Status", "Sesi"};
        private final List<Tugas> data = new ArrayList<>();

        void setData(List<Tugas> list) { data.clear(); data.addAll(list); fireTableDataChanged(); }
        void add(Tugas t) { data.add(t); fireTableRowsInserted(data.size() - 1, data.size() - 1); }
        Tugas get(int row) { return data.get(row); }

        void removeById(int id) {
            for (int i = 0; i < data.size(); i++) {
                if (data.get(i).id == id) { data.remove(i); fireTableRowsDeleted(i, i); return; }
            }
        }

        void refresh(Tugas t) {
            int i = data.indexOf(t);
            if (i >= 0) fireTableRowsUpdated(i, i);
        }

        @Override public int getRowCount() { return data.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }

        @Override public Object getValueAt(int r, int c) {
            Tugas t = data.get(r);
            switch (c) {
                case 0: return t.id;
                case 1: return t.judul;
                case 2: return fmt(t.durasiDetik);
                case 3: return fmt(t.sisaDetik);
                case 4: return t.status;
                default: return t.jumlahSesi;
            }
        }
    }

    // ====================== STATE & THREAD ======================
    private final TugasDao dao = new TugasDao();

    // Thread untuk tick countdown (1 detik) dan thread terpisah untuk operasi database
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(daemon("countdown"));
    private final ExecutorService dbExecutor =
            Executors.newSingleThreadExecutor(daemon("database"));

    private final Object lock = new Object();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger sisaDetik = new AtomicInteger(0);
    private ScheduledFuture<?> ticker;
    private Tugas aktif; // tugas yang sedang/terakhir dijalankan (hanya diubah dari EDT)

    // ====================== KOMPONEN UI ======================
    private final TugasTableModel model = new TugasTableModel();
    private final JTable table = new JTable(model);
    private final JTextField txtJudul = new JTextField(20);
    private final JSpinner spMenit = new JSpinner(new SpinnerNumberModel(25, 0, 180, 1));
    private final JSpinner spDetik = new JSpinner(new SpinnerNumberModel(0, 0, 59, 1));
    private final JLabel lblTugas = new JLabel("Belum ada tugas aktif", SwingConstants.CENTER);
    private final JLabel lblWaktu = new JLabel("00:00", SwingConstants.CENTER);
    private final JProgressBar bar = new JProgressBar(0, 100);
    private final JButton btnStart = new JButton("Start / Resume");
    private final JButton btnPause = new JButton("Pause");
    private final JButton btnStop = new JButton("Stop / Reset");

    public TodoFokusApp() {
        super("To-Do dengan Countdown Fokus");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setSize(720, 560);
        setLocationRelativeTo(null);

        buildUi();
        wireEvents();

        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { tutupAplikasi(); }
        });

        muatData();
    }

    private void buildUi() {
        // --- Panel input (atas) ---
        JPanel input = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        input.setBorder(BorderFactory.createTitledBorder("Tambah Tugas"));
        JButton btnTambah = new JButton("Tambah");
        JButton btnHapus = new JButton("Hapus");
        input.add(new JLabel("Judul:"));
        input.add(txtJudul);
        input.add(new JLabel("Menit:"));
        input.add(spMenit);
        input.add(new JLabel("Detik:"));
        input.add(spDetik);
        input.add(btnTambah);
        input.add(btnHapus);

        // --- Tabel (tengah) ---
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(24);
        table.getColumnModel().getColumn(0).setMaxWidth(50);
        table.getColumnModel().getColumn(1).setPreferredWidth(280);

        // --- Panel timer (bawah) ---
        lblTugas.setFont(lblTugas.getFont().deriveFont(Font.BOLD, 14f));
        lblWaktu.setFont(new Font(Font.MONOSPACED, Font.BOLD, 48));
        bar.setStringPainted(true);

        JPanel tombol = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 6));
        tombol.add(btnStart);
        tombol.add(btnPause);
        tombol.add(btnStop);

        JPanel timer = new JPanel(new BorderLayout(4, 4));
        timer.setBorder(BorderFactory.createTitledBorder("Fokus"));
        timer.add(lblTugas, BorderLayout.NORTH);
        timer.add(lblWaktu, BorderLayout.CENTER);
        JPanel selatan = new JPanel(new BorderLayout());
        selatan.add(bar, BorderLayout.NORTH);
        selatan.add(tombol, BorderLayout.CENTER);
        timer.add(selatan, BorderLayout.SOUTH);

        setLayout(new BorderLayout(8, 8));
        add(input, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(timer, BorderLayout.SOUTH);

        btnTambah.addActionListener(e -> tambahTugas());
        btnHapus.addActionListener(e -> hapusTugas());
        btnPause.setEnabled(false);
    }

    private void wireEvents() {
        btnStart.addActionListener(e -> mulai());
        btnPause.addActionListener(e -> jeda());
        btnStop.addActionListener(e -> hentikan());

        // Saat tidak ada countdown berjalan, tampilkan pratinjau tugas yang dipilih
        table.getSelectionModel().addListSelectionListener(e -> {
            if (e.getValueIsAdjusting() || running.get()) return;
            Tugas t = tugasTerpilih();
            if (t != null) tampilkan(t, t.sisaDetik);
        });
    }

    // ====================== DATABASE HELPER ======================
    /** Jalankan job di thread database, lalu kirim hasilnya ke EDT. */
    private <T> void runDb(Callable<T> job, Consumer<T> onSuccess) {
        dbExecutor.execute(() -> {
            try {
                T result = job.call();
                SwingUtilities.invokeLater(() -> onSuccess.accept(result));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> tampilError(ex));
            }
        });
    }

    /** Simpan progres satu tugas secara asynchronous (nilai disalin dulu agar aman antar-thread). */
    private void simpanAsync(Tugas t) {
        final int id = t.id, sisa = t.sisaDetik, sesi = t.jumlahSesi;
        final Status st = t.status;
        dbExecutor.execute(() -> {
            try {
                dao.updateProgress(id, sisa, st, sesi);
            } catch (SQLException ex) {
                SwingUtilities.invokeLater(() -> tampilError(ex));
            }
        });
    }

    private void muatData() {
        runDb(() -> {
            dao.pulihkanStatusRunning();
            return dao.findAll();
        }, list -> {
            model.setData(list);
            if (!list.isEmpty()) table.setRowSelectionInterval(0, 0);
        });
    }

    // ====================== AKSI TUGAS ======================
    private void tambahTugas() {
        String judul = txtJudul.getText().trim();
        int durasi = (int) spMenit.getValue() * 60 + (int) spDetik.getValue();
        if (judul.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Judul tugas tidak boleh kosong.");
            return;
        }
        if (durasi <= 0) {
            JOptionPane.showMessageDialog(this, "Durasi minimal 1 detik.");
            return;
        }
        runDb(() -> {
            int id = dao.insert(judul, durasi);
            return new Tugas(id, judul, durasi, durasi, Status.PENDING, 0);
        }, t -> {
            model.add(t);
            txtJudul.setText("");
        });
    }

    private void hapusTugas() {
        Tugas t = tugasTerpilih();
        if (t == null) return;
        if (running.get() && aktif == t) {
            JOptionPane.showMessageDialog(this, "Tugas sedang berjalan. Pause/Stop dulu sebelum menghapus.");
            return;
        }
        if (JOptionPane.showConfirmDialog(this, "Hapus tugas \"" + t.judul + "\"?",
                "Konfirmasi", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;

        if (aktif == t) { aktif = null; resetTampilan(); }
        runDb(() -> { dao.delete(t.id); return t.id; }, model::removeById);
    }

    // ====================== KONTROL COUNTDOWN ======================
    private void mulai() {
        Tugas t = tugasTerpilih();
        if (t == null) {
            JOptionPane.showMessageDialog(this, "Pilih tugas terlebih dahulu.");
            return;
        }
        if (running.get()) {
            if (aktif != t) {
                JOptionPane.showMessageDialog(this,
                        "Masih ada tugas yang berjalan: \"" + aktif.judul + "\".\n"
                                + "Hanya satu tugas aktif pada satu waktu. Pause/Stop dulu.");
            }
            return;
        }
        if (t.status == Status.DONE) {
            JOptionPane.showMessageDialog(this, "Tugas sudah selesai. Gunakan Stop / Reset untuk mengulang sesi.");
            return;
        }

        synchronized (lock) {
            aktif = t;
            int awal = t.sisaDetik > 0 ? t.sisaDetik : t.durasiDetik;
            sisaDetik.set(awal);
            t.sisaDetik = awal;
            t.status = Status.RUNNING;
            running.set(true);
            ticker = scheduler.scheduleAtFixedRate(this::tick, 1, 1, TimeUnit.SECONDS);
        }
        model.refresh(t);
        tampilkan(t, t.sisaDetik);
        aturTombol();
        simpanAsync(t); // titik sinkronisasi: START
    }

    /** Dipanggil thread "countdown" tiap 1 detik. Tidak menyentuh komponen Swing secara langsung. */
    private void tick() {
        synchronized (lock) {
            if (!running.get()) return;
            final int s = sisaDetik.decrementAndGet();
            final Tugas t = aktif;
            SwingUtilities.invokeLater(() -> {
                if (!running.get() && s > 0) return; // abaikan tick basi setelah pause/stop
                t.sisaDetik = Math.max(s, 0);
                tampilkan(t, t.sisaDetik);
                model.refresh(t);
            });
            if (s <= 0) selesai();
        }
    }

    /** Dipanggil dari dalam lock saat waktu habis. */
    private void selesai() {
        if (!running.compareAndSet(true, false)) return;
        if (ticker != null) ticker.cancel(false);
        final Tugas t = aktif;
        SwingUtilities.invokeLater(() -> {
            t.sisaDetik = 0;
            t.status = Status.DONE;
            t.jumlahSesi++;
            tampilkan(t, 0);
            model.refresh(t);
            aturTombol();
            simpanAsync(t); // titik sinkronisasi: SELESAI (auto-mark DONE + catat sesi)
            Toolkit.getDefaultToolkit().beep();
            JOptionPane.showMessageDialog(this, "Sesi fokus selesai: \"" + t.judul + "\"");
        });
    }

    private void jeda() {
        if (!running.get()) return;
        synchronized (lock) {
            if (!running.compareAndSet(true, false)) return;
            if (ticker != null) ticker.cancel(false);
            aktif.sisaDetik = sisaDetik.get();
            aktif.status = Status.PAUSED;
        }
        model.refresh(aktif);
        aturTombol();
        simpanAsync(aktif); // titik sinkronisasi: PAUSE
    }

    private void hentikan() {
        Tugas t = (aktif != null && (running.get() || aktif.status == Status.PAUSED)) ? aktif : tugasTerpilih();
        if (t == null) return;
        synchronized (lock) {
            if (running.get() && aktif == t) {
                running.set(false);
                if (ticker != null) ticker.cancel(false);
            }
        }
        t.sisaDetik = t.durasiDetik;
        t.status = Status.PENDING;
        if (aktif == t) sisaDetik.set(t.durasiDetik);
        model.refresh(t);
        tampilkan(t, t.sisaDetik);
        aturTombol();
        simpanAsync(t); // titik sinkronisasi: STOP
    }

    /** Dipanggil saat window ditutup: simpan state terakhir lalu matikan semua thread. */
    private void tutupAplikasi() {
        synchronized (lock) {
            if (running.compareAndSet(true, false)) {
                if (ticker != null) ticker.cancel(false);
                aktif.sisaDetik = sisaDetik.get();
                aktif.status = Status.PAUSED;
                simpanAsync(aktif); // titik sinkronisasi: WINDOW CLOSE
            }
        }
        scheduler.shutdownNow();
        dbExecutor.shutdown(); // biarkan antrean simpan selesai dulu
        try {
            dbExecutor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        dispose();
        System.exit(0);
    }

    // ====================== UTILITAS UI ======================
    private Tugas tugasTerpilih() {
        int row = table.getSelectedRow();
        return row < 0 ? null : model.get(row);
    }

    private void tampilkan(Tugas t, int sisa) {
        lblTugas.setText(t.judul + "  [" + t.status + "]");
        lblWaktu.setText(fmt(sisa));
        bar.setMaximum(Math.max(t.durasiDetik, 1));
        bar.setValue(t.durasiDetik - sisa);
        bar.setString(fmt(t.durasiDetik - sisa) + " / " + fmt(t.durasiDetik));
    }

    private void resetTampilan() {
        lblTugas.setText("Belum ada tugas aktif");
        lblWaktu.setText("00:00");
        bar.setValue(0);
        bar.setString("");
    }

    private void aturTombol() {
        boolean jalan = running.get();
        btnStart.setEnabled(!jalan);
        btnPause.setEnabled(jalan);
    }

    private void tampilError(Exception ex) {
        JOptionPane.showMessageDialog(this, "Terjadi kesalahan database:\n" + ex.getMessage(),
                "Error", JOptionPane.ERROR_MESSAGE);
    }

    private static String fmt(int totalDetik) {
        int d = Math.max(totalDetik, 0);
        return String.format("%02d:%02d", d / 60, d % 60);
    }

    private static ThreadFactory daemon(String nama) {
        return r -> {
            Thread th = new Thread(r, nama);
            th.setDaemon(true);
            return th;
        };
    }

    // ====================== MAIN ======================
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) { }
            new TodoFokusApp().setVisible(true);
        });
    }
}