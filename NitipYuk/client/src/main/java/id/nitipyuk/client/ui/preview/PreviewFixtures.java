package id.nitipyuk.client.ui.preview;

import java.util.List;

/** Synthetic design data. This package is referenced only by DesignPreviewApplication. */
record PreviewOrder(
        String title,
        String category,
        String location,
        String requester,
        String runner,
        String budget,
        String fee,
        String deadline,
        String status) { }

final class PreviewFixtures {
    static final List<PreviewOrder> ORDERS = List.of(
            new PreviewOrder("Bahan masak untuk akhir pekan", "Bahan makanan", "Pasar Terong, Makassar",
                    "Rani P.", null, "Rp125.000", "Rp8.000", "Hari ini, 16.30", "Tersedia"),
            new PreviewOrder("Kopi bubuk dan gula aren", "Kebutuhan", "Toko Kopi Ujung, Makassar",
                    "Fajar R.", null, "Rp82.000", "Rp7.000", "Hari ini, 18.00", "Tersedia"),
            new PreviewOrder("Susu dan roti tawar", "Makanan", "Minimarket Karebosi",
                    "Nisa A.", "Dina A.", "Rp58.000", "Rp6.000", "Besok, 09.00", "Diterima runner"),
            new PreviewOrder("Buah untuk bekal keluarga", "Bahan makanan", "Pasar Pannampu",
                    "Dina A.", "Nisa A.", "Rp95.000", "Rp8.000", "Besok, 10.00", "Sedang dibeli"),
            new PreviewOrder("Bumbu dapur untuk masakan rumah", "Bahan makanan", "Pasar Pabaeng-baeng",
                    "Bimo S.", null, "Rp73.000", "Rp7.000", "Besok, 11.00", "Tersedia"));

    static List<PreviewOrder> availableOrders() {
        return ORDERS.stream().filter(order -> "Tersedia".equals(order.status())).toList();
    }

    static List<PreviewOrder> myRequests() {
        return ORDERS.stream().filter(order -> "Nisa A.".equals(order.requester())).toList();
    }

    static List<PreviewOrder> myRuns() {
        return ORDERS.stream().filter(order -> "Nisa A.".equals(order.runner())).toList();
    }

    private PreviewFixtures() { }
}
