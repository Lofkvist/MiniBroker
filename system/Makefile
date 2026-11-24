# Compiled .class files go into out/ instead of cluttering this folder.
OUT := out

.PHONY: build run clean

build:
	javac -d $(OUT) *.java

run: build
	java -cp $(OUT) Main

clean:
	rm -rf $(OUT) *.class
