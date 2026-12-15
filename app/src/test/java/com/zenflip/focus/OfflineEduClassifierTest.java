package com.zenflip.focus;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.*;

public class OfflineEduClassifierTest {

    @Test
    public void classifiesAcademicLecturesAsEducational() {
        OfflineEduClassifier.Result physics = OfflineEduClassifier.classify(
                "Current Electricity Class 12 Physics One Shot | NCERT + PYQs",
                "Physics Wallah",
                "",
                Collections.emptyList(),
                null
        );
        assertTrue(physics.isEducational);
        assertTrue(physics.confidencePercent >= 70);

        OfflineEduClassifier.Result literature = OfflineEduClassifier.classify(
                "Macbeth Act 4 Scene 1 Line by Line Explanation ISC Class 12",
                "Study with Sudhir",
                "",
                Collections.emptyList(),
                null
        );
        assertTrue(literature.isEducational);

        OfflineEduClassifier.Result coding = OfflineEduClassifier.classify(
                "Dynamic Programming Tutorial for Beginners - Java & DSA",
                "Take U Forward",
                "",
                Collections.emptyList(),
                null
        );
        assertTrue(coding.isEducational);
    }

    @Test
    public void classifiesEntertainmentVideosAsNonEducational() {
        OfflineEduClassifier.Result gaming = OfflineEduClassifier.classify(
                "BGMI 1v4 Clutch Montage Funny Moments | Conqueror Rank Push",
                "Techno Gamerz",
                "",
                Collections.emptyList(),
                null
        );
        assertFalse(gaming.isEducational);

        OfflineEduClassifier.Result music = OfflineEduClassifier.classify(
                "Latest Bollywood Romantic Hit Songs Official Music Video Jukebox",
                "T-Series",
                "",
                Collections.emptyList(),
                null
        );
        assertFalse(music.isEducational);
    }

    @Test
    public void hardNonEduTitleOverridesEvenWhitelistedChannel() {
        OfflineEduClassifier.Result prank = OfflineEduClassifier.classify(
                "Funny Moments Roast Compilation Try Not To Laugh",
                "My Custom Teacher",
                "",
                Collections.singletonList("My Custom Teacher"),
                null
        );
        assertFalse(prank.isEducational);
    }
}
