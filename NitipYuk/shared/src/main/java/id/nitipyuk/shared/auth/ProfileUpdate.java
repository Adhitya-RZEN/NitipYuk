package id.nitipyuk.shared.auth;

/** Editable private biodata; deliberately carries no account identifier. */
public record ProfileUpdate(
        String displayName,
        String university,
        String faculty,
        String department,
        String studyProgram,
        Integer entryYear,
        String bio) {
}
