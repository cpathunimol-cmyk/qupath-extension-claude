package qupath.ext.claude;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import qupath.lib.images.ImageData;
import qupath.lib.objects.PathDetectionObject;
import qupath.lib.objects.PathObject;

/**
 * The facts about the open image that go to AnythingLLM. Objects get short IDs (A1, A2...) the answer can cite. No
 * file, project or object names are included: they often hold case numbers, and AnythingLLM keeps what it receives.
 */
record CaseContext(String text, Map<PathObject, String> ids) {

    private static final int MAX_OBJECTS = 10;
    private static final int MAX_MEASUREMENTS = 30;

    static CaseContext of(ImageData<BufferedImage> imageData) {
        var sb = new StringBuilder("QUPATH CONTEXT\n");
        var ids = new LinkedHashMap<PathObject, String>();
        if (imageData == null)
            return new CaseContext(sb.append("No image open.\n").toString(), ids);
        var hierarchy = imageData.getHierarchy();
        var cal = imageData.getServer().getPixelCalibration();
        boolean microns = cal.hasPixelSizeMicrons();
        sb.append("Image type: ").append(imageData.getImageType()).append(", pixel size: ")
          .append(microns ? String.format("%.3f um", cal.getAveragedPixelSizeMicrons()) : "unknown").append('\n');
        sb.append("Annotations by class: ").append(byClass(hierarchy.getAnnotationObjects())).append('\n');
        sb.append("Detections by class: ").append(byClass(hierarchy.getDetectionObjects())).append('\n');

        var objects = new ArrayList<PathObject>();
        for (var o : hierarchy.getSelectionModel().getSelectedObjects())
            if (o.hasROI())
                objects.add(o);
        if (objects.isEmpty())
            objects.addAll(hierarchy.getAnnotationObjects());
        if (objects.size() > MAX_OBJECTS)
            sb.append("(only the first ").append(MAX_OBJECTS).append(" of ").append(objects.size())
              .append(" objects are listed)\n");
        for (var o : objects.subList(0, Math.min(objects.size(), MAX_OBJECTS))) {
            String id = "A" + (ids.size() + 1);
            ids.put(o, id);
            var roi = o.getROI();
            sb.append('[').append(id).append("] class=").append(o.getPathClass() == null ? "none" : o.getPathClass())
              .append(", shape=").append(roi.getRoiName());
            if (roi.isArea())
                sb.append(", area=").append(String.format("%.0f", microns
                        ? roi.getScaledArea(cal.getPixelWidthMicrons(), cal.getPixelHeightMicrons()) : roi.getArea()))
                  .append(microns ? " um^2" : " px^2");
            sb.append('\n');
            var measurements = o.getMeasurementList();
            var names = measurements.getNames();
            for (var name : names.stream().limit(MAX_MEASUREMENTS).toList())
                sb.append("    ").append(name).append(" = ").append(number(measurements.get(name))).append('\n');
            if (names.size() > MAX_MEASUREMENTS)
                sb.append("    (").append(names.size() - MAX_MEASUREMENTS).append(" more measurements not listed)\n");
            if (roi.isArea()) {
                var inside = hierarchy.getObjectsForROI(PathDetectionObject.class, roi);
                if (!inside.isEmpty())
                    sb.append("    detections inside: ").append(byClass(inside)).append('\n');
            }
        }
        if (ids.isEmpty())
            sb.append("No annotations.\n");
        return new CaseContext(sb.toString(), ids);
    }

    private static String number(double v) {
        return Double.isNaN(v) ? "NaN" : String.format("%.4g", v);
    }

    private static String byClass(java.util.Collection<? extends PathObject> objects) {
        var counts = new TreeMap<String, Integer>();
        for (var o : objects)
            counts.merge(o.getPathClass() == null ? "unclassified" : o.getPathClass().toString(), 1, Integer::sum);
        return counts.isEmpty() ? "none" : counts.toString();
    }
}
