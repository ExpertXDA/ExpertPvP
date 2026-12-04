package dev.expertpvp.modules;

import java.util.*;

/** Immutable grouping metadata. Source recording bytes, timestamps and IDs are never rewritten. */
public record MatchManifest(UUID viewId,long revision,String operation,List<RoundRef> rounds,List<SegmentRef> segments,
                            boolean partial,String reason) {
    public static final int MAX_ROUNDS=8192,MAX_SEGMENTS=256;
    public record RoundKey(UUID sourceMatchId,long roundId){public RoundKey{Objects.requireNonNull(sourceMatchId);if(roundId<1)throw new IllegalArgumentException("Invalid round identity");}}
    public record RoundRef(UUID sourceMatchId,long roundId,long startUs,Long endUs,String outcome,String profileId,int profileVersion){
        public RoundRef{Objects.requireNonNull(sourceMatchId);if(roundId<1||startUs<0||endUs!=null&&endUs<startUs||profileVersion<1)throw new IllegalArgumentException("Invalid source round range");text(outcome,64);text(profileId,128);}
        public RoundKey key(){return new RoundKey(sourceMatchId,roundId);}
    }
    public record SegmentRef(UUID recordingId,UUID sourceMatchId,String fileName,long startUs,long endUs,
                             long firstEventSeq,long lastEventSeq,boolean partial,String reason){
        public SegmentRef{
            Objects.requireNonNull(recordingId);Objects.requireNonNull(sourceMatchId);
            if(!Objects.equals(fileName,recordingId+".eprj")||startUs<0||endUs<startUs||firstEventSeq<1||lastEventSeq<firstEventSeq)throw new IllegalArgumentException("Invalid recording segment reference");
            text(reason,512);
        }
    }
    public MatchManifest{
        Objects.requireNonNull(viewId);if(revision<1)throw new IllegalArgumentException("Invalid manifest revision");text(operation,64);text(reason,1024);
        boolean trustedRounds=rounds instanceof PersistentList<?>,trustedSegments=segments instanceof PersistentList<?>;
        if(!trustedRounds)rounds=List.copyOf(rounds);if(!trustedSegments)segments=List.copyOf(segments);
        if(rounds.size()>MAX_ROUNDS||segments.size()>MAX_SEGMENTS)throw new IllegalArgumentException("Match metadata reference cap");
        if(!trustedRounds){Set<RoundKey> seen=new HashSet<>();for(RoundRef round:rounds)if(!seen.add(round.key()))throw new IllegalArgumentException("Duplicate source round reference");rounds=PersistentList.copyOf(rounds);}
        if(!trustedSegments){Set<UUID> files=new HashSet<>();for(SegmentRef segment:segments)if(!files.add(segment.recordingId()))throw new IllegalArgumentException("Duplicate recording segment reference");segments=PersistentList.copyOf(segments);}
    }
    MatchManifest appendRecordedRound(RoundRef round,boolean partial){
        Objects.requireNonNull(round);if(rounds.size()>=MAX_ROUNDS)throw new IllegalStateException("Logical round metadata cap");
        if(!round.sourceMatchId().equals(viewId))throw new IllegalArgumentException("Recorded round source differs from manifest");
        if(!rounds.isEmpty()){
            RoundRef previous=rounds.getLast();
            if(!previous.sourceMatchId().equals(round.sourceMatchId())||previous.roundId()==Long.MAX_VALUE||round.roundId()!=previous.roundId()+1)throw new IllegalArgumentException("Recorded rounds must be contiguous");
        }
        return new MatchManifest(viewId,revision+1,operation,persistent(rounds).appended(round),segments,this.partial||partial,reason);
    }
    MatchManifest finishRecordedRound(long roundId,long endUs,String outcome,boolean partial){
        List<RoundRef> updated=rounds;
        if(!rounds.isEmpty()){
            RoundRef first=rounds.getFirst();long offset=roundId-first.roundId();
            if(offset>=0&&offset<rounds.size()){
                int index=(int)offset;RoundRef found=rounds.get(index);
                if(found.sourceMatchId().equals(viewId)&&found.roundId()==roundId)updated=persistent(rounds).replaced(index,new RoundRef(found.sourceMatchId(),found.roundId(),found.startUs(),endUs,outcome,found.profileId(),found.profileVersion()));
            }
        }
        return new MatchManifest(viewId,revision+1,operation,updated,segments,this.partial||partial,reason);
    }
    MatchManifest appendSegment(SegmentRef segment,boolean partial){
        Objects.requireNonNull(segment);if(segments.stream().anyMatch(ref->ref.recordingId().equals(segment.recordingId())))return this;
        if(segments.size()>=MAX_SEGMENTS)throw new IllegalStateException("Logical recording segment cap256");
        return new MatchManifest(viewId,revision+1,operation,rounds,persistent(segments).appended(segment),this.partial||partial,reason);
    }
    MatchManifest revise(boolean partial,String reason){return new MatchManifest(viewId,revision+1,operation,rounds,segments,this.partial||partial,reason);}
    @SuppressWarnings("unchecked") private static <E> PersistentList<E> persistent(List<E> values){return (PersistentList<E>)values;}
    private static final class PersistentList<E> extends AbstractList<E> implements RandomAccess {
        private static final class Node<E> {
            final Node<E> left,right;final E value;final int height,size;
            Node(Node<E> left,E value,Node<E> right){this.left=left;this.value=value;this.right=right;height=Math.max(height(left),height(right))+1;size=size(left)+size(right)+1;}
        }
        private final Node<E> root;
        private PersistentList(Node<E> root){this.root=root;}
        static <E> PersistentList<E> copyOf(List<E> values){Object[] copy=values.toArray();return new PersistentList<>(build(copy,0,copy.length));}
        PersistentList<E> appended(E value){return new PersistentList<>(insert(root,size(),Objects.requireNonNull(value)));}
        PersistentList<E> replaced(int index,E value){Objects.checkIndex(index,size());return new PersistentList<>(replace(root,index,Objects.requireNonNull(value)));}
        @Override public E get(int index){Objects.checkIndex(index,size());Node<E> node=root;int remaining=index;while(node!=null){int left=size(node.left);if(remaining<left)node=node.left;else if(remaining==left)return node.value;else{remaining-=left+1;node=node.right;}}throw new AssertionError("Persistent list index");}
        @Override public int size(){return size(root);}
        @Override public Iterator<E> iterator(){return new Iterator<>(){
            private final Deque<Node<E>> pending=new ArrayDeque<>();{left(root);}
            private void left(Node<E> node){while(node!=null){pending.push(node);node=node.left;}}
            public boolean hasNext(){return !pending.isEmpty();}
            public E next(){if(pending.isEmpty())throw new NoSuchElementException();Node<E> node=pending.pop();left(node.right);return node.value;}
        };}
        private static <E> Node<E> build(Object[] values,int from,int to){if(from>=to)return null;int middle=(from+to)>>>1;@SuppressWarnings("unchecked") E value=(E)values[middle];return new Node<>(build(values,from,middle),value,build(values,middle+1,to));}
        private static <E> Node<E> insert(Node<E> node,int index,E value){
            if(node==null)return new Node<>(null,value,null);int left=size(node.left);
            if(index<=left)return balance(new Node<>(insert(node.left,index,value),node.value,node.right));
            return balance(new Node<>(node.left,node.value,insert(node.right,index-left-1,value)));
        }
        private static <E> Node<E> replace(Node<E> node,int index,E value){int left=size(node.left);if(index<left)return new Node<>(replace(node.left,index,value),node.value,node.right);if(index==left)return new Node<>(node.left,value,node.right);return new Node<>(node.left,node.value,replace(node.right,index-left-1,value));}
        private static <E> Node<E> balance(Node<E> node){
            int delta=height(node.left)-height(node.right);
            if(delta>1){if(height(node.left.left)<height(node.left.right))return rotateRight(new Node<>(rotateLeft(node.left),node.value,node.right));return rotateRight(node);}
            if(delta<-1){if(height(node.right.right)<height(node.right.left))return rotateLeft(new Node<>(node.left,node.value,rotateRight(node.right)));return rotateLeft(node);}
            return node;
        }
        private static <E> Node<E> rotateLeft(Node<E> node){Node<E> right=node.right;return new Node<>(new Node<>(node.left,node.value,right.left),right.value,right.right);}
        private static <E> Node<E> rotateRight(Node<E> node){Node<E> left=node.left;return new Node<>(left.left,left.value,new Node<>(left.right,node.value,node.right));}
        private static int height(Node<?> node){return node==null?0:node.height;}
        private static int size(Node<?> node){return node==null?0:node.size;}
    }
    private static void text(String value,int cap){if(value==null||value.length()>cap||value.chars().anyMatch(c->c==0))throw new IllegalArgumentException("Invalid match metadata text");}
}
