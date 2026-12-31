package com.forgeflow.mes.order;

import java.awt.Color;
import java.awt.image.BufferedImage;
import org.junit.Test;
import static org.junit.Assert.*;

public class ArtworkCandidatesTest {
    @Test public void imageDistanceIsOnlyAClueAndNearColorsRankAheadOfDifferentOnes() {
        int[] blue=grid(0,0,250), similar=grid(3,2,245), white=grid(255,255,255);
        assertEquals(100,ArtworkCandidates.similarity(blue,blue));
        assertTrue(ArtworkCandidates.similarity(blue,similar)>95);
        assertTrue(ArtworkCandidates.similarity(blue,white)<65);
    }

    private int[] grid(int r,int g,int b) {
        BufferedImage img=new BufferedImage(41,39,BufferedImage.TYPE_INT_RGB);
        for(int x=0;x<41;x++) for(int y=0;y<39;y++) img.setRGB(x,y,new Color(r,g,b).getRGB());
        return ArtworkCandidates.grid(img);
    }
}
