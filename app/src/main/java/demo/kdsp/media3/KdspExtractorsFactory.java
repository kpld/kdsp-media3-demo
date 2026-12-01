package demo.kdsp.media3;

import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorsFactory;

/** {@link ExtractorsFactory} that produces the KDSP extractor. */
public final class KdspExtractorsFactory implements ExtractorsFactory {

    @Override
    public Extractor[] createExtractors() {
        return new Extractor[] {new KdspExtractor()};
    }
}
