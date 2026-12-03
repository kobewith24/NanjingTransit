package cn.njtransit;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Objects;

/** Nanjing main urban area. Sparse city traffic samples, NOT bus GPS observations. */
final class RoadProfile {
    private static final java.util.Map<String,double[][]> FACTORS = java.util.Map.of(
            "南京",load("nanjing"),"扬州",load("321000"),"镇江",load("321100"),"常州",load("320400"));
    static boolean available(String city) { return FACTORS.containsKey(city); }
    static double factor(String city, boolean working, int hour) {
        var curve=FACTORS.get(city);
        return curve==null ? 1.0 : curve[working?0:1][hour];
    }

    static double factor(boolean working, int hour) {
        return factor("南京",working,hour);
    }

    private static double[][] load(String code) {
        var sum = new double[2][3];
        var count = new int[2];
        try (var in = RoadProfile.class.getResourceAsStream("/network/road-"+code+".tsv");
             var reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(in), StandardCharsets.UTF_8))) {
            for (var row : reader.lines().skip(1).toList()) {
                var cols = row.split("\t");
                int kind = TravelDay.of(LocalDate.parse(cols[0])).working() ? 0 : 1;
                // Equal weights for each displayed date and its corresponding prior-year reference.
                for (int p = 0; p < 3; p++)
                    sum[kind][p] += Double.parseDouble(cols[1+p]) + Double.parseDouble(cols[4+p]);
                count[kind] += 2;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var curve = new double[2][24];
        for (int k = 0; k < 2; k++) {
            if (count[k] == 0) throw new IllegalStateException("Missing traffic day type");
            double day = sum[k][0]/count[k], am = sum[k][1]/count[k], pm = sum[k][2]/count[k];
            // Model daytime as 07–19, including two half-weight shoulder hours.
            double mid = Math.max(1, (12*day - 2.5*(am+pm))/7);
            for (int h = 0; h < 24; h++) {
                curve[k][h] = switch (h) {
                    case 6 -> (1+am)/2;
                    case 7,8 -> am;
                    case 9 -> (am+mid)/2;
                    case 10,11,12,13,14,15,20 -> mid;
                    case 16,19 -> (mid+pm)/2;
                    case 17,18 -> pm;
                    case 21 -> (1+mid)/2;
                    default -> 1;
                };
            }
        }
        // Assume the base time represents weekday midday, with 65% sensitive to traffic.
        double base = curve[0][12];
        for (double[] hours : curve)
            for (int h = 0; h < 24; h++) hours[h] = 1 + .65*(hours[h]/base - 1);
        return curve;
    }
}