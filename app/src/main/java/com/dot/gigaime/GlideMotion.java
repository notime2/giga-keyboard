package com.dot.gigaime;

final class GlideMotion {
    private final float threshold;
    private float startX,startY;
    private char startKey;
    private boolean armed, gliding;

    GlideMotion(float threshold) { this.threshold = threshold; }
    void down(float x,float y,char key,boolean allowed) {
        startX=x; startY=y; startKey=key; armed=allowed && key != 0; gliding=false;
    }
    boolean armed() { return armed; }
    boolean update(float x,float y,char key) {
        if (!armed) return false;
        float dx=x-startX, dy=y-startY, distance=dx*dx+dy*dy;
        if (distance >= threshold*threshold && key != 0 && key != startKey) gliding=true;
        return gliding;
    }
    void reset() { armed=false; gliding=false; }
}
