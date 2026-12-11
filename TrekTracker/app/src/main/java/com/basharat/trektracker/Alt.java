package com.basharat.trektracker;

import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;

/** Height above sea level from the GPS, the same way Altura does it. */
final class Alt {

    private Alt() { }

    /** GGA sentences carry altitude above mean sea level straight from the GPS chip. Returns {msl, geoidSep}. */
    static double[] parseGga(String msg) {
        if (msg == null || msg.length() < 7 || msg.charAt(0) != '$' || !msg.startsWith("GGA", 3)) return null;
        String[] f = msg.split(",");
        if (f.length < 12) return null;
        try {
            if (f[6].isEmpty() || f[6].equals("0") || f[9].isEmpty()) return null;
            double msl = Double.parseDouble(f[9]);
            double sep = f[11].isEmpty() ? Double.NaN : Double.parseDouble(f[11]);
            return new double[]{msl, sep};
        } catch (NumberFormatException e) { return null; }
    }

    /** Best height above sea level for this fix, or NaN. Do not call on the main thread. */
    static double msl(Context c, Location l, double nmeaMsl, double nmeaSep, long nmeaTime) {
        if (!l.hasAltitude()) return Double.NaN;
        double ell = l.getAltitude();
        boolean gps = LocationManager.GPS_PROVIDER.equals(l.getProvider());
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                Location copy = new Location(l);
                if (!copy.hasMslAltitude()) new android.location.altitude.AltitudeConverter().addMslAltitudeToLocation(c, copy);
                if (copy.hasMslAltitude()) return copy.getMslAltitudeMeters();
            } catch (Throwable ignored) { }
        }
        if (gps && !Double.isNaN(nmeaMsl) && System.currentTimeMillis() - nmeaTime < 5000) return nmeaMsl;
        if (gps && !Double.isNaN(nmeaSep)) return ell - nmeaSep;
        return ell;
    }
}
