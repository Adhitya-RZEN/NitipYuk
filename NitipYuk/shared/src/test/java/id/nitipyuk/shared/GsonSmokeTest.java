package id.nitipyuk.shared;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import com.google.gson.Strictness;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GsonSmokeTest {
    private final Gson gson = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    @Test
    void roundTripsUnicodeText() {
        String text = "Titip café";

        assertEquals(text, gson.fromJson(gson.toJson(text), String.class));
    }

    @Test
    void rejectsMalformedJsonInStrictMode() {
        assertThrows(JsonSyntaxException.class, () -> gson.fromJson("'Titip'", String.class));
    }
}
