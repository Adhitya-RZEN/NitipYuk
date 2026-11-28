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
            new PreviewOrder("Print materi kuliah", "Dokumen", "Percetakan dekat Gerbang Unhas",
                    "Rani P.", null, "Rp24.000", "Rp5.000", "Hari ini, 16.30", "Tersedia"),
            new PreviewOrder("Kopi dan gula aren", "Minuman", "Kantin Student Center Unhas",
                    "Fajar R.", null, "Rp82.000", "Rp7.000", "Hari ini, 18.00", "Tersedia"),
            new PreviewOrder("Susu dan roti tawar", "Bahan makanan", "Minimarket Perintis Kemerdekaan",
                    "Nisa A.", "Dina A.", "Rp58.000", "Rp6.000", "Besok, 09.00", "Diambil"),
            new PreviewOrder("Buah untuk bekal kuliah", "Buah", "Pasar Tamalanrea",
                    "Dina A.", "Nisa A.", "Rp95.000", "Rp8.000", "Besok, 10.00", "Sedang dibeli"),
            new PreviewOrder("Bumbu dapur untuk masak", "Bahan makanan", "Warung sekitar Kampus Tamalanrea",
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
