package com.asterion.nexus;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class NexusDocumentDialogueTest {
    private static NexusDocumentComprehensionCore.Output read(List<String> pages,String question)throws Exception{
        return NexusDocumentComprehensionCore.analyze(target->{
            for(int i=0;i<pages.size();i++){
                String p=pages.get(i);var stream=new NexusDocumentComprehensionCore.Sentences(i,"Page "+(i+1),"native_text",target);
                for(int at=0;at<p.length();){int next=Math.min(p.length(),at+11);if(next<p.length()&&Character.isHighSurrogate(p.charAt(next-1)))next--;
                    stream.accept(p.substring(at,next));at=next;}
                stream.finish();
            }
        },question,null,NexusDocumentComprehensionCore.Detail.DETAILED,4<<20,null,()->{});
    }
    @Test public void actualAdjacentNamedSpeakerSupportsExactFirstPersonQuotationAcrossSentenceBreak()throws Exception{
        String literal="Professor Rowan continued.\n\n“Dr. Morgan is my sibling.”\n\nA pause followed. The observer carried a compass. 🦉";
        var answer=read(List.of(literal),"What relation is Dr. Morgan to Professor Rowan?");
        assertTrue(answer.text(),answer.text().contains("Professor Rowan states: “Dr. Morgan is my sibling.”"));
        assertTrue(answer.text(),answer.text().contains("not independent assertions"));
        assertTrue(answer.method().contains("exact dialogue attribution"));
        for(var a:answer.citations())assertEquals(a.source(),literal.substring(literal.offsetByCodePoints(0,(int)a.startCodePoint()),literal.offsetByCodePoints(0,(int)a.endCodePoint())));
    }
    @Test public void explicitPostQuoteSpeakerWorksButConflictingAndUnresolvedSpeakersDoNotJoin()throws Exception{
        var actual=read(List.of("“The northern archive is mine,” replied Inspector Chen. The day ended."),"What archive did Inspector Chen say was theirs?");
        assertTrue(actual.text(),actual.text().contains("Inspector Chen states"));
        var conflict=read(List.of("Inspector Chen said: “The northern archive is mine,” replied Doctor Rowan."),"What archive did Inspector Chen say was theirs?");
        assertFalse(conflict.method().contains("exact dialogue attribution"));
        var pronoun=read(List.of("Inspector Chen looked at Rowan. He said: “The northern archive is mine.”"),"What archive did Inspector Chen say was theirs?");
        assertFalse(pronoun.method().contains("exact dialogue attribution"));
    }
    @Test public void postQuoteReporterCannotBePassedToAdjacentDifferentUtterance()throws Exception{
        String literal="“Who controls the archive?” asked Inspector Chen. “I own the northern archive.”\n\nDoctor Rowan continued. “I own the southern archive.”";
        var answer=read(List.of(literal),"What archive did Inspector Chen say was theirs?");
        assertFalse(answer.text(),answer.text().contains("Inspector Chen states: “I own the northern archive."));
        var known=read(List.of(literal),"What archive did Doctor Rowan say was theirs?");
        assertTrue(known.text(),known.text().contains("Doctor Rowan states: “I own the southern archive."));
    }
    @Test public void absentExplicitChoiceCannotBeAnsweredBySimilarPredicateAndKnownSubject()throws Exception{
        var answer=read(List.of("Inspector Chen was trying to drive the nail through a board."),"Which vehicle did Inspector Chen drive?");
        assertTrue(answer.text(),answer.text().contains("A directly supported answer to this question is not established"));
        assertTrue(answer.text(),answer.text().contains("Similar wording alone does not establish it"));
        assertFalse(answer.text(),answer.text().contains("Relevant stated information:"));
        var supported=read(List.of("Inspector Chen was driving a vehicle called Cedar."),"Which vehicle did Inspector Chen drive?");
        assertFalse(supported.text(),supported.text().contains("explicitly requested choice was not observed"));
    }
}
