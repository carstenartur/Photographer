package com.photographer.focusstack.cr3.imagej.design;

final class Components {
    private final int[] parent;

    Components(int size) {
        parent = new int[size];
        reset();
    }

    void reset() {
        java.util.Arrays.fill(parent, -1);
    }

    int root(int i) {
        while (parent[i] >= 0) {
            if (parent[parent[i]] >= 0) parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    boolean join(int a, int b) {
        int left = root(a);
        int right = root(b);
        if (left == right) return false;
        if (parent[left] > parent[right]) {
            int swap = left;
            left = right;
            right = swap;
        }
        parent[left] += parent[right];
        parent[right] = left;
        return true;
    }
}
