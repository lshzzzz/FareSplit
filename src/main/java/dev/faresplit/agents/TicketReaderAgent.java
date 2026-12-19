package dev.faresplit.agents;

import dev.faresplit.FareSplitProperties;
import dev.faresplit.agent.Json;
import dev.faresplit.flights.Airports;
import dev.faresplit.model.Models.Airport;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeType;

/**
 * Reads a ticket, booking confirmation or itinerary image with a vision model. The model only copies what
 * is printed; code checks airports, dates and the order of flights, and builds the trip sentence itself.
 * The traveller confirms the result before any pricing runs, so a misread never reaches the comparison unseen.
 */
@Component
public class TicketReaderAgent {

    private static final String SYSTEM = """
            You read one image of a flight ticket, boarding pass, booking confirmation or itinerary.
            Copy only what is printed in the image. Never guess. If something is not visible, use null.
            List the flights in travel order. Use the 3-letter airport code as printed; if only a city name
            is printed, give the city name. Dates as YYYY-MM-DD. paidAmount is the total price for the
            whole booking as printed, and paidCurrency its 3-letter currency code.
            Reply with JSON only, in exactly this shape:
            {"segments":[{"from":"SIN","to":"NRT","date":"YYYY-MM-DD"}],"adults":1,"paidAmount":1234.50,"paidCurrency":"SGD"}
            """;

    public record Segment(String from, String to, String date) {}

    public record Read(List<Segment> segments, Integer adults, BigDecimal paidAmount, String paidCurrency) {}

    /** What the page shows for confirmation: an editable trip sentence, the price read, and notes. */
    public record TicketDraft(String request, BigDecimal paidAmount, String paidCurrency, List<String> notes, String model) {}

    private final ChatModel vision;
    private final String modelName;
    private final Airports airports;

    public TicketReaderAgent(FareSplitProperties props, Airports airports) {
        var v = props.visionLlm();
        this.vision = OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
                .baseUrl(v.baseUrl()).apiKey(v.apiKey()).model(v.model()).temperature(0.0).build()).build();
        this.modelName = v.model();
        this.airports = airports;
    }

    public TicketDraft read(byte[] image, String mimeType) {
        String feedback = "";
        List<String> problems = List.of("the image could not be read");
        for (int attempt = 1; attempt <= 2; attempt++) {
            UserMessage user = UserMessage.builder()
                    .text("Read the flights and the total price from this image." + feedback)
                    .media(new Media(MimeType.valueOf(mimeType), new ByteArrayResource(image)))
                    .build();
            String text = vision.call(new Prompt(List.of(new SystemMessage(SYSTEM), user)))
                    .getResult().getOutput().getText();
            Read read = Json.parse(text, Read.class);
            problems = new ArrayList<>();
            TicketDraft draft = toDraft(read, problems);
            if (draft != null) return draft;
            feedback = "\nYour previous answer was rejected: " + String.join("; ", problems)
                    + ". Look at the image again and copy only what is printed.";
        }
        throw new IllegalArgumentException("Could not read a usable trip from the image: " + String.join("; ", problems)
                + ". Type the trip in the box instead.");
    }

    /** All checks and all arithmetic (nights between flights) are code. Returns null and fills problems if unusable. */
    TicketDraft toDraft(Read read, List<String> problems) {
        if (read == null || read.segments() == null || read.segments().isEmpty()) {
            problems.add("no flights were returned");
            return null;
        }
        List<Segment> segs = read.segments();
        if (segs.size() > 4) problems.add("at most 4 flights are supported");
        List<Airport> from = new ArrayList<>(), to = new ArrayList<>();
        List<LocalDate> dates = new ArrayList<>();
        for (int i = 0; i < segs.size(); i++) {
            Segment s = segs.get(i);
            // A city with several airports (e.g. Tokyo) is settled by the code printed on the connecting flight.
            Airport a = resolve(s.from(), i > 0 ? segs.get(i - 1).to() : null);
            Airport b = resolve(s.to(), i + 1 < segs.size() ? segs.get(i + 1).from() : null);
            if (a == null) problems.add("'" + s.from() + "' is not a supported airport");
            if (b == null) problems.add("'" + s.to() + "' is not a supported airport");
            from.add(a);
            to.add(b);
            try {
                dates.add(LocalDate.parse(String.valueOf(s.date())));
            } catch (Exception e) {
                problems.add("date '" + s.date() + "' is not YYYY-MM-DD");
            }
        }
        if (!problems.isEmpty()) return null;
        for (int i = 1; i < segs.size(); i++) {
            if (!to.get(i - 1).code().equals(from.get(i).code())) {
                problems.add("flight " + (i + 1) + " does not start where flight " + i + " ends");
            }
            long nights = ChronoUnit.DAYS.between(dates.get(i - 1), dates.get(i));
            if (nights < 1 || nights > 30) problems.add("flights " + i + " and " + (i + 1) + " must be 1 to 30 days apart");
        }
        if (!problems.isEmpty()) return null;

        List<String> notes = new ArrayList<>();
        Airport origin = from.get(0);
        boolean returnsHome = segs.size() > 1 && to.get(segs.size() - 1).code().equals(origin.code());
        int stops = returnsHome ? segs.size() - 1 : segs.size();
        if (stops > 3) {
            problems.add("at most 3 stops are supported");
            return null;
        }
        StringBuilder sentence = new StringBuilder(label(origin));
        for (int i = 0; i < stops; i++) {
            long nights;
            if (i + 1 < segs.size()) {
                nights = ChronoUnit.DAYS.between(dates.get(i), dates.get(i + 1));
            } else {
                nights = 3;
                notes.add("The image shows no flight after " + to.get(i).city() + ", so 3 nights there is assumed.");
            }
            sentence.append(i == 0 ? " to " : ", then ").append(label(to.get(i))).append(" for ").append(nights)
                    .append(nights == 1 ? " night" : " nights");
        }
        sentence.append(", then back to ").append(origin.city()).append(". Leaving ").append(dates.get(0)).append(", ");
        int adults = read.adults() == null || read.adults() < 1 || read.adults() > 6 ? 1 : read.adults();
        sentence.append(adults).append(adults == 1 ? " adult." : " adults.");
        if (!returnsHome) {
            notes.add("The image shows no flight back to " + origin.city() + ". FareSplit always prices the flight home, "
                    + "so its totals include one more flight than this ticket.");
        }

        BigDecimal paid = read.paidAmount();
        String currency = read.paidCurrency() == null ? null : read.paidCurrency().strip().toUpperCase(Locale.ROOT);
        if (paid == null || paid.signum() <= 0 || currency == null || !currency.matches("[A-Z]{3}")) {
            paid = null;
            currency = null;
            notes.add("No total price could be read from the image. Type what you paid to compare.");
        }
        notes.add("Read from your image by " + modelName + ". Check it and correct anything before you run.");
        return new TicketDraft(sentence.toString(), paid, currency, notes, modelName);
    }

    private Airport resolve(String codeOrCity, String neighbour) {
        if (codeOrCity == null || codeOrCity.isBlank()) return null;
        Airport byCode = airports.get(codeOrCity.strip());
        if (byCode != null) return byCode;
        List<Airport> matches = airports.search(codeOrCity);
        if (matches.size() == 1) return matches.get(0);
        Airport hint = neighbour == null ? null : airports.get(neighbour.strip());
        return hint != null && matches.contains(hint) ? hint : null; // still ambiguous: reject, never guess
    }

    private static String label(Airport a) {
        return a.city() + " (" + a.code() + ")";
    }
}
